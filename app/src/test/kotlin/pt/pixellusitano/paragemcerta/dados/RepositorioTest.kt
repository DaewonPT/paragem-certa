package pt.pixellusitano.paragemcerta.dados

import androidx.room.Room
import app.cash.turbine.test
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import pt.pixellusitano.paragemcerta.core.fontes.cm.CarrisMetropolitana
import pt.pixellusitano.paragemcerta.core.fontes.geoapi.GeoApi
import pt.pixellusitano.paragemcerta.core.fontes.servidor.Interruptores
import pt.pixellusitano.paragemcerta.core.fontes.servidor.ServidorParagemCerta
import pt.pixellusitano.paragemcerta.core.fontes.transitous.Transitous
import pt.pixellusitano.paragemcerta.core.fontes.transitous.chaveDoNome
import pt.pixellusitano.paragemcerta.core.modelo.Chegada
import pt.pixellusitano.paragemcerta.core.modelo.Etapa
import pt.pixellusitano.paragemcerta.core.modelo.Filtros
import pt.pixellusitano.paragemcerta.core.modelo.Fonte
import pt.pixellusitano.paragemcerta.core.modelo.Lugar
import pt.pixellusitano.paragemcerta.core.modelo.Modo
import pt.pixellusitano.paragemcerta.core.modelo.Paragem
import pt.pixellusitano.paragemcerta.core.modelo.ParagemEtapa
import pt.pixellusitano.paragemcerta.core.modelo.RefParagem
import pt.pixellusitano.paragemcerta.core.modelo.TipoLugar
import pt.pixellusitano.paragemcerta.core.modelo.Veiculo
import pt.pixellusitano.paragemcerta.core.rede.Http
import pt.pixellusitano.paragemcerta.core.rede.Resposta
import pt.pixellusitano.paragemcerta.core.rede.Resultado
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Http falso por URL: cada pedido usa a próxima resposta da fila do primeiro prefixo que coincide. Um URL sem fila leva 404
 * (as paragens da CM agora também pedem os veículos e os percursos).
 */
class HttpPorUrl(vararg filas: Pair<String, List<() -> Resposta>>) : Http {
    private val filas = filas.map { it.first to it.second.toMutableList() }
    val pedidos: MutableList<String> = CopyOnWriteArrayList() // os veículos e os percursos das chegadas pedem-se noutro fio
    override suspend fun get(url: String): Resposta {
        pedidos += url
        val fila = filas.firstOrNull { url.contains(it.first) }?.second ?: return Resposta(404, "")
        return (if (fila.size > 1) fila.removeAt(0) else fila.first())()
    }
}

fun fixture(nome: String): String =
    requireNotNull(HttpPorUrl::class.java.getResource("/fixtures/$nome")) { "fixture $nome em falta" }.readText()

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class RepositorioTest {
    private val bd = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), BaseDados::class.java)
        .allowMainThreadQueries()
        .setQueryExecutor { it.run() }
        .setTransactionExecutor { it.run() }
        .build()
    private val manha = Instant.parse("2026-10-26T05:00:00Z")
    private val terminal = RefParagem(Fonte.CM, "060419")

    private fun repo(http: Http, relogio: () -> Instant = { manha }) =
        Repositorio(bd, CarrisMetropolitana(http), Transitous(http), GeoApi(http), relogio = relogio)

    @After fun fechar() = bd.close()

    @Test fun cacheSemRede() = runTest {
        val http = HttpPorUrl("arrivals" to listOf({ Resposta(200, fixture("cm-arrivals-060419.json")) }, { throw IOException("sem rede") }))
        repo(http).chegadas(terminal).test {
            val primeira = awaitItem()
            assertEquals(3, primeira.chegadas.size)
            assertFalse(primeira.semLigacao)
            val segunda = awaitItem()
            assertEquals(primeira.chegadas, segunda.chegadas)
            assertTrue(segunda.semLigacao)
            assertEquals(primeira.atualizadoEm, segunda.atualizadoEm)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test fun chegadasAgoraFazUmaSoConsultaDaFonteDaParagem() = runTest {
        val http = HttpPorUrl(
            "arrivals" to listOf({ Resposta(200, fixture("cm-arrivals-060419.json")) }),
            "stoptimes" to listOf({ Resposta(200, fixture("transitous-stoptimes.json")) }),
        )
        val cm = repo(http).chegadasAgora(terminal) as Resultado.Ok
        assertEquals(3, cm.valor.size)
        assertEquals(1, http.pedidos.size)
        assertTrue(http.pedidos.single().contains("arrivals/by_stop/060419"))
        val outra = repo(http).chegadasAgora(RefParagem(Fonte.TRANSITOUS, "pt-Carris_3803")) as Resultado.Ok
        assertEquals(listOf("201"), outra.valor.map { it.linhaNome })
        assertTrue(http.pedidos.last().contains("stoptimes"))
    }

    @Test fun chegadasAgoraDevolveAFalhaSemRepetir() = runTest {
        val http = HttpPorUrl("arrivals" to listOf({ Resposta(503, "") }))
        val r = repo(http).chegadasAgora(terminal)
        assertEquals(Resultado.Falha(503, limite = true), r)
        assertEquals(1, http.pedidos.size)
    }

    @Test fun limiteDePedidosEsperaAntesDeRepetir() = runTest {
        val http = HttpPorUrl("arrivals" to listOf({ Resposta(429, "") }))
        repo(http).chegadas(terminal).test {
            assertTrue(awaitItem().tempoRealIndisponivel)
            advanceTimeBy(19_000)
            assertEquals(1, http.pedidos.size)
            advanceTimeBy(2_000)
            awaitItem()
            assertEquals(2, http.pedidos.size)
            cancelAndIgnoreRemainingEvents()
        }
    }

    // A contagem lê-se antes do awaitItem: parado nele, o runTest salta sozinho para o fim da espera.
    @Test fun guardadasDeHaPoucoEsperamORestoDoIntervalo() = runTest {
        val resposta = { Resposta(200, fixture("cm-arrivals-060419.json")) }
        repo(HttpPorUrl("arrivals" to listOf(resposta))).atualizarGuardadas(terminal, manha.minusSeconds(5))
        val http = HttpPorUrl("arrivals" to listOf(resposta))
        repo(http).chegadas(terminal).test {
            assertEquals(manha.minusSeconds(5), awaitItem().atualizadoEm)
            advanceTimeBy(14_000)
            assertEquals(0, http.pedidos.count { "arrivals" in it })
            advanceTimeBy(2_000)
            assertEquals(1, http.pedidos.count { "arrivals" in it })
            assertEquals(manha, awaitItem().atualizadoEm)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test fun guardadasNoFuturoEsperamNoMaximoUmIntervalo() = runTest {
        // Guardadas às 06:00 e lidas às 05:00: o relógio do telemóvel andou para trás.
        val resposta = { Resposta(200, fixture("cm-arrivals-060419.json")) }
        repo(HttpPorUrl("arrivals" to listOf(resposta))).atualizarGuardadas(terminal, manha.plusSeconds(3_600))
        val http = HttpPorUrl("arrivals" to listOf(resposta))
        repo(http).chegadas(terminal).test {
            assertEquals(manha.plusSeconds(3_600), awaitItem().atualizadoEm)
            advanceTimeBy(19_000)
            assertEquals(0, http.pedidos.count { "arrivals" in it })
            advanceTimeBy(2_000)
            assertEquals(1, http.pedidos.count { "arrivals" in it })
            awaitItem()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test fun paragemSemChegadas() = runTest {
        val http = HttpPorUrl("arrivals" to listOf({ Resposta(200, "[]") }))
        repo(http).chegadas(terminal).test {
            val e = awaitItem()
            assertTrue(e.chegadas.isEmpty())
            assertFalse(e.semLigacao)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test fun pesquisaSemAcentosNemMaiusculas() = runTest {
        val http = HttpPorUrl(
            "/stops" to listOf({ Resposta(200, fixture("cm-stops.json")) }),
            "/lines" to listOf({ Resposta(200, fixture("cm-lines.json")) }),
            "geocode" to listOf({ Resposta(200, "[]") }),
        )
        val r = repo(http)
        assertTrue(r.atualizarRede())
        assertTrue(r.pesquisar("sodre").any { it.nome == "Cais do Sodré (Terminal)" })
        assertTrue(r.pesquisar("cais  do").any { it.nome == "Cais do Sodré (Terminal)" })
        assertEquals("#C61D23", r.linhaCm("3708")?.cor)
    }

    @Test fun paragemDoCatalogoQueFaltaFicaGuardada() = runTest {
        // Uma estação da CP que o telemóvel nunca viu (o Transitous só chega à base por paragensNaZona e pesquisar).
        val cascais = Paragem(RefParagem(Fonte.TRANSITOUS, "pt-CP_94-30007"), "Cascais", 38.6979, -9.4215, null)
        val r = repo(semRede)
        assertNull(r.paragem(cascais.ref))
        r.guardarParagemSeFalta(cascais)
        assertEquals(cascais, r.paragem(cascais.ref))
    }

    @Test fun paragemQueJaEstaGuardadaNaoEPisada() = runTest {
        // A da CM leva as linhas que lá passam: guardar por cima apagava-as.
        val guardada = ParagemEntidade(
            terminal.chave, "CM", terminal.id, "Cais do Sodré (Terminal)", chaveDoNome("Cais do Sodré (Terminal)"), 38.7058, -9.1448, null, "3708,1009",
        )
        bd.paragens().guardar(listOf(guardada))
        repo(semRede).guardarParagemSeFalta(Paragem(terminal, "Cais do Sodré", 0.0, 0.0, true))
        assertEquals(guardada, bd.paragens().porChave(terminal.chave))
    }

    @Test fun mostraOGuardadoAntesDeAPrimeiraRespostaChegar() = runTest {
        val rapido = HttpPorUrl("arrivals" to listOf({ Resposta(200, fixture("cm-arrivals-060419.json")) }))
        repo(rapido).chegadas(terminal).test { awaitItem(); cancelAndIgnoreRemainingEvents() }
        val lento = object : Http {
            override suspend fun get(url: String): Resposta { kotlinx.coroutines.delay(30_000); return Resposta(200, "[]") }
        }
        repo(lento).chegadas(terminal).test {
            val primeira = awaitItem()
            assertEquals(3, primeira.chegadas.size)
            assertFalse(primeira.semLigacao)
            cancelAndIgnoreRemainingEvents()
        }
    }

    private val semRede = object : Http {
        override suspend fun get(url: String): Resposta { kotlinx.coroutines.delay(30_000); return Resposta(200, "[]") }
    }

    @Test fun chegadasGuardadasGuardamOSentidoEOPadrao() = runTest {
        repo(HttpPorUrl("arrivals" to listOf({ Resposta(200, fixture("cm-arrivals-060419.json")) }))).chegadas(terminal).test {
            awaitItem()
            cancelAndIgnoreRemainingEvents()
        }
        repo(semRede).chegadas(terminal).test {
            val guardadas = awaitItem().chegadas
            assertEquals(listOf(0, 1, 0), guardadas.map { it.sentido })
            assertEquals(listOf("3708_0_1", "3708_0_2", "3708_0_1"), guardadas.map { it.padrao })
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test fun guardadasEstragadasNaoPartem() = runTest {
        bd.chegadas().guardar(ChegadasGuardadasEntidade(terminal.chave, "{isto não é json", manha.epochSecond))
        assertNull(repo(semRede).chegadasGuardadas(terminal, manha))
        // Nem o ecrã da paragem, que lê as mesmas: fica sem nada guardado até a rede responder.
        repo(HttpPorUrl("arrivals" to listOf({ Resposta(200, fixture("cm-arrivals-060419.json")) }))).chegadas(terminal).test {
            assertEquals(3, awaitItem().chegadas.size)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test fun chegadasGuardadasSoTrazemAsQueAindaVem() = runTest {
        val http = HttpPorUrl("arrivals" to listOf({ Resposta(200, fixture("cm-arrivals-060419.json")) }))
        repo(http).atualizarGuardadas(terminal, manha)
        val (lista, em) = repo(semRede).chegadasGuardadas(terminal, manha)!!
        assertEquals(3, lista.size)
        assertEquals(manha, em)
        assertTrue(repo(semRede).chegadasGuardadas(terminal, manha.plusSeconds(86_400))!!.first.isEmpty())
    }

    @Test fun nadaGuardadoDaNull() = runTest { assertNull(repo(semRede).chegadasGuardadas(terminal, manha)) }

    @Test fun atualizarGuardadasSoGuardaOQueVeio() = runTest {
        val http = HttpPorUrl("arrivals" to listOf({ Resposta(200, fixture("cm-arrivals-060419.json")) }, { Resposta(500, "") }))
        assertEquals(3, (repo(http).atualizarGuardadas(terminal, manha) as Resultado.Ok).valor.size)
        val depois = manha.plusSeconds(10)
        assertEquals(Resultado.Falha(500, limite = false), repo(http).atualizarGuardadas(terminal, depois))
        assertEquals("a falha não toca no que estava guardado", manha, repo(semRede).chegadasGuardadas(terminal, manha)!!.second)
    }

    @Test fun chegadasGuardadasAntesDoSentidoAindaLeemSe() = runTest {
        // O que a 0.3 guardou não tem "sentido" nem "padrao".
        val antiga = """[{"fonte":"CM","linhaId":"3708","linhaNome":"3708","destino":"Lisboa (C. Sodré)","programada":1792992300,"prevista":null,""" +
            """"idViagem":null,"idVeiculo":null,"modo":"AUTOCARRO","cor":null,"acessivel":null}]"""
        bd.chegadas().guardar(ChegadasGuardadasEntidade(terminal.chave, antiga, manha.epochSecond))
        repo(semRede).chegadas(terminal).test {
            val c = awaitItem().chegadas.single()
            assertEquals("Lisboa (C. Sodré)", c.destino)
            assertNull(c.sentido)
            assertNull(c.padrao)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test fun planearDaOsAcentosQueABaseEAPesquisaConhecem() = runTest {
        // A CP escreve "Cais do Sodre" e "Alcantara -  Mar"; a base conhece o Cais do Sodré (a 100 m) e a pessoa escolheu o destino pela pesquisa.
        bd.paragens().guardar(
            listOf(
                ParagemEntidade(
                    "TRANSITOUS:pt-Transtejo-Soflusa_5", "TRANSITOUS", "pt-Transtejo-Soflusa_5", "Cais do Sodré", chaveDoNome("Cais do Sodré"),
                    38.705, -9.1455, null,
                ),
            ),
        )
        val http = HttpPorUrl("plan" to listOf({ Resposta(200, fixture("transitous-plan-cascais.json")) }))
        val de = Lugar("A minha posição", 38.7062, -9.1442, TipoLugar.POSICAO)
        val para = Lugar("Alcântara - Mar", 38.7024, -9.1741, TipoLugar.PARAGEM)
        val rotas = (repo(http).planear(de, para, manha, false, Filtros()) as Resultado.Ok).valor.itinerarios
        val comboio = rotas[0].etapas.first { !it.aPe }
        assertEquals("Cais do Sodré", comboio.de.nome) // da base
        assertEquals(listOf("Cais do Sodré", "Santos", "Alcântara - Mar", "Belem", "Algés"), comboio.paragens.map { it.nome })
        // "Santos" e "Belem" não têm correspondência (e o "Algés" da rota seguinte corrige o "Alges"): ficam como vêm.
    }

    @Test fun planearSemNadaConhecidoDeixaOsNomesComoVem() = runTest {
        val http = HttpPorUrl("plan" to listOf({ Resposta(200, fixture("transitous-plan-cascais.json")) }))
        val de = Lugar("A minha posição", 38.7062, -9.1442, TipoLugar.POSICAO)
        val para = Lugar("Casa", 38.7022, -9.2292, TipoLugar.LOCAL)
        val rotas = (repo(http).planear(de, para, manha, false, Filtros()) as Resultado.Ok).valor.itinerarios
        assertEquals(listOf("Cais do Sodre", "Santos", "Alcantara - Mar", "Belem", "Algés"), rotas[0].etapas.first { !it.aPe }.paragens.map { it.nome })
    }

    @Test fun paragemDaCmComEspacosAMaisDaOsAcentosAsRotas() = runTest {
        // A CM a escrever "Cais do  Sodré" (dois espaços) junto da estação que a CP, na rota, escreve "Cais do Sodre".
        val paragens = """[{"id":"999001","long_name":"Cais do  Sodré","lat":38.7061,"lon":-9.1452,"line_ids":["3708"]}]"""
        val http = HttpPorUrl(
            "/stops" to listOf({ Resposta(200, paragens) }),
            "/lines" to listOf({ Resposta(200, fixture("cm-lines.json")) }),
            "plan" to listOf({ Resposta(200, fixture("transitous-plan-cascais.json")) }),
        )
        val r = repo(http)
        assertTrue(r.atualizarRede())
        val de = Lugar("A minha posição", 38.7062, -9.1442, TipoLugar.POSICAO)
        val para = Lugar("Casa", 38.7022, -9.2292, TipoLugar.LOCAL)
        val comboio = (r.planear(de, para, manha, false, Filtros()) as Resultado.Ok).valor.itinerarios[0].etapas.first { !it.aPe }
        assertEquals("Cais do Sodré", comboio.de.nome)
    }

    @Test fun planearDaOsCursoresDasPaginas() = runTest {
        val http = HttpPorUrl("plan" to listOf({ Resposta(200, fixture("transitous-plan.json")) }))
        val de = Lugar("A minha posição", 38.7062, -9.1442, TipoLugar.POSICAO)
        val para = Lugar("Oriente", 38.7678, -9.0990, TipoLugar.LOCAL)
        val plano = (repo(http).planear(de, para, manha, false, Filtros(), cursor = "LATER|1793503740") as Resultado.Ok).valor
        assertEquals("EARLIER|1793498820", plano.anterior)
        assertEquals("LATER|1793503740", plano.seguinte)
        assertTrue(http.pedidos.single().contains("pageCursor=LATER%7C1793503740"))
    }

    // As rotas 1 e 3 do transitous-plan.json apanham o 210 na 060419 da CM às 02:30 e às 03:30 de 2026-11-01.
    private val comEmbarqueCm = fixture("transitous-plan.json").replace("pt-Carris_3804", "pt-Carris-Metropolitana_360419")
    private val tres = { Duration.ofSeconds(3) }
    private val daqui = Lugar("A minha posição", 38.7062, -9.1442, TipoLugar.POSICAO)
    private val oriente = Lugar("Oriente", 38.7678, -9.0990, TipoLugar.LOCAL)
    private val as0220 = Instant.parse("2026-11-01T02:20:00Z")

    // O 210 das 02:30 na 060419 com 5 min de atraso.
    private val atrasoDas0230 = """[{"line_id":"210","headsign":"x","scheduled_arrival_unix":${Instant.parse("2026-11-01T02:30:00Z").epochSecond},""" +
        """"estimated_arrival_unix":${Instant.parse("2026-11-01T02:35:00Z").epochSecond},"trip_id":"T1","pattern_id":"210_0_1"}]"""

    private suspend fun Repositorio.semCorrecao(agora: Instant = as0220) =
        (planearLargo(daqui, oriente, agora, Filtros()) as Resultado.Ok).valor.itinerarios

    private suspend fun Repositorio.corrigidas(agora: Instant = as0220, prazo: () -> Duration = tres) =
        (planearComTempoReal(daqui, oriente, agora, Filtros(), prazo) as Resultado.Ok).valor.itinerarios

    @Test fun planearComTempoRealPede20MinAntesComJanelaLarga() = runTest {
        val http = HttpPorUrl("plan" to listOf({ Resposta(200, fixture("transitous-plan.json")) }))
        val r = repo(http)
        r.planearComTempoReal(daqui, oriente, manha, Filtros(), tres)
        r.planearComTempoReal(daqui, oriente, manha, Filtros(), tres, cursor = "LATER|1")
        assertEquals(2, http.pedidos.size)
        http.pedidos.forEach { assertTrue(it, it.contains("time=2026-10-26T04:40:00Z") && it.contains("numItineraries=12&maxItineraries=24&searchWindow=2400")) }
        assertTrue(http.pedidos[1], http.pedidos[1].contains("pageCursor=LATER%7C1"))
    }

    @Test fun seAsRotasJaPassaramTodasPedeAsDeAgora() = runTest {
        // A 1.ª resposta só tem rotas de há horas; a 2.ª, pedida a contar de agora, é a que se mostra.
        val http = HttpPorUrl("plan" to listOf({ Resposta(200, fixture("transitous-plan.json")) }, { Resposta(200, fixture("transitous-plan.json")) }))
        val depois = Instant.parse("2026-11-01T09:00:00Z")
        val plano = (repo(http).planearComTempoReal(daqui, oriente, depois, Filtros(), tres) as Resultado.Ok).valor
        assertEquals(2, http.pedidos.size)
        assertTrue(http.pedidos[0], http.pedidos[0].contains("time=2026-11-01T08:40:00Z"))
        assertTrue(http.pedidos[1], http.pedidos[1].contains("time=2026-11-01T09:00:00Z") && !http.pedidos[1].contains("searchWindow"))
        assertEquals(3, plano.itinerarios.size)
        assertEquals(null to null, plano.anterior to plano.seguinte) // os cursores são de outro pedido
    }

    @Test fun semRotasNenhumasNaoPedeOutraVez() = runTest {
        val http = HttpPorUrl("plan" to listOf({ Resposta(200, """{"itineraries":[],"direct":[]}""") }))
        assertTrue((repo(http).planearComTempoReal(daqui, oriente, as0220, Filtros(), tres) as Resultado.Ok).valor.itinerarios.isEmpty())
        assertEquals(1, http.pedidos.size)
    }

    @Test fun partidasPassadasSaemSempre() = runTest {
        val http = HttpPorUrl("plan" to listOf({ Resposta(200, comEmbarqueCm) }), "arrivals" to listOf({ Resposta(503, "") }))
        val r = repo(http).corrigidas(Instant.parse("2026-11-01T02:28:30Z"))
        assertEquals(listOf("2026-11-01T02:29:00Z", "2026-11-01T03:28:00Z").map(Instant::parse), r.map { it.partida })
    }

    @Test fun atrasoDaCmCorrigeAsRotas() = runTest {
        val repo = repo(HttpPorUrl("plan" to listOf({ Resposta(200, comEmbarqueCm) }), "arrivals" to listOf({ Resposta(200, atrasoDas0230) })))
        // O Room guarda as chegadas fora do relógio do teste: com o prazo no relógio virtual, este saltava logo para os 3 s.
        val r = withContext(Dispatchers.Default) { repo.corrigidas() }
        assertEquals(Instant.parse("2026-11-01T02:33:00Z"), r[0].partida)
        assertEquals(Instant.parse("2026-11-01T02:35:00Z"), r[0].etapas[1].partida)
        assertTrue(r[0].etapas[1].aoVivo)
        // O 210 das 03:30 não tem chegada na lista: fica como veio.
        assertEquals(repo.semCorrecao()[2], r[2])
    }

    @Test fun chegadasLentasDeixamAsRotasSemCorrecaoNoPrazo() = runTest {
        val http = object : Http {
            override suspend fun get(url: String): Resposta = when {
                "plan" in url -> Resposta(200, comEmbarqueCm)
                "arrivals" in url -> { delay(10_000); Resposta(200, "[]") }
                else -> Resposta(404, "")
            }
        }
        val repo = repo(http)
        val r = repo.corrigidas()
        assertEquals(3_000, testScheduler.currentTime)
        assertEquals(repo.semCorrecao(), r)
    }

    @Test fun chegadasEmFalhaDeixamAsRotasSemCorrecao() = runTest {
        val repo = repo(HttpPorUrl("plan" to listOf({ Resposta(200, comEmbarqueCm) }), "arrivals" to listOf({ Resposta(503, "") })))
        assertEquals(repo.semCorrecao(), repo.corrigidas())
    }

    @Test fun prazoGastoNaoPedeChegadas() = runTest {
        for (prazo in listOf(0L, -1L)) {
            val http = HttpPorUrl("plan" to listOf({ Resposta(200, comEmbarqueCm) }), "arrivals" to listOf({ Resposta(200, atrasoDas0230) }))
            val repo = repo(http)
            val r = repo.corrigidas(prazo = { Duration.ofMillis(prazo) })
            assertEquals(0, http.pedidos.count { "arrivals" in it })
            assertEquals(repo.semCorrecao(), r)
        }
    }

    /** Uma etapa em veículo que sai da paragem [id] (null = a fonte não o dá) às [partida]. */
    private fun etapaEmVeiculo(id: String?, linha: String, destino: String?, partida: Instant) = Etapa(
        aPe = false, modo = Modo.AUTOCARRO, linhaNome = linha, linhaId = null, destino = destino,
        de = Lugar("Origem", 38.70, -9.14, TipoLugar.PARAGEM), para = Lugar("Destino", 38.75, -9.10, TipoLugar.PARAGEM),
        partida = partida, chegada = partida.plusSeconds(900), partidaProgramada = partida, aoVivo = false,
        paragensIntermedias = 3, desenho = emptyList(), cor = null,
        paragens = listOfNotNull(id?.let { ParagemEtapa(it, "Origem", 38.70, -9.14, partida) }),
    )

    @Test fun proximasPartidasDaCmUsamACm() = runTest {
        val http = HttpPorUrl(
            "arrivals" to listOf({ Resposta(200, fixture("cm-arrivals-060419.json")) }),
            "stoptimes" to listOf({ Resposta(200, fixture("transitous-stoptimes.json")) }),
        )
        // A paragem do Transitous "pt-Carris-Metropolitana_360419" é a 060419 da Carris Metropolitana.
        val etapa = etapaEmVeiculo("pt-Carris-Metropolitana_360419", "3708", "Lisboa (C. Sodré)", Instant.parse("2026-10-26T05:25:00Z"))
        val partidas = repo(http).proximasPartidas(etapa)!!
        // A CM não separa por sentido (uma das três vai para a Costa da Caparica); ordem pela hora prevista ou, sem ela, a planeada.
        assertEquals(listOf(1792992540L, 1792992600L, 1792995900L), partidas.map { (it.prevista ?: it.programada).epochSecond })
        assertTrue(partidas.all { it.fonte == Fonte.CM && it.linhaNome == "3708" })
        assertTrue(http.pedidos.single { "arrivals" in it }.contains("arrivals/by_stop/060419"))
    }

    @Test fun proximasPartidasDeOutroOperadorUsamOTransitous() = runTest {
        val http = HttpPorUrl(
            "arrivals" to listOf({ Resposta(200, fixture("cm-arrivals-060419.json")) }),
            "stoptimes" to listOf({ Resposta(200, fixture("transitous-stoptimes.json")) }),
        )
        val repositorio = repo(http)
        val etapa = etapaEmVeiculo("pt-Carris_3803", "201", "Cais Sodré", Instant.parse("2026-10-27T01:54:00Z"))
        val partidas = repositorio.proximasPartidas(etapa)!!
        assertEquals(listOf("201"), partidas.map { it.linhaNome })
        assertTrue(partidas.all { it.fonte == Fonte.TRANSITOUS })
        assertTrue(http.pedidos.single().contains("stoptimes?stopId=pt-Carris_3803"))
        // Outra linha na mesma paragem: pedido feito, mas nenhuma partida serve (lista vazia, não nulo).
        assertEquals(emptyList<Chegada>(), repositorio.proximasPartidas(etapa.copy(linhaNome = "999")))
    }

    @Test fun paragemRepetidaPedeUmaVez() = runTest {
        val http = HttpPorUrl("stoptimes" to listOf({ Resposta(200, fixture("transitous-stoptimes.json")) }))
        val repositorio = repo(http)
        val etapa = etapaEmVeiculo("pt-Carris_3803", "201", "Cais Sodré", Instant.parse("2026-10-27T01:54:00Z"))
        // Três rotas a sair da mesma paragem (linha e hora diferentes): as chegadas pedem-se uma vez.
        repositorio.proximasPartidas(etapa, manha)
        repositorio.proximasPartidas(etapa.copy(linhaNome = "999"), manha.plusSeconds(10))
        repositorio.proximasPartidas(etapa.copy(partidaProgramada = etapa.partidaProgramada.plusSeconds(3600)), manha.plusSeconds(19))
        assertEquals(1, http.pedidos.size)
        // Passados 20 s já não servem: volta a perguntar.
        repositorio.proximasPartidas(etapa, manha.plusSeconds(21))
        assertEquals(2, http.pedidos.size)
    }

    @Test fun semIdDeParagemDaNulo() = runTest {
        val http = HttpPorUrl("" to listOf({ Resposta(200, "[]") }))
        val repositorio = repo(http)
        assertNull(repositorio.proximasPartidas(etapaEmVeiculo(null, "201", null, manha)))
        assertNull(repositorio.proximasPartidas(etapaEmVeiculo(null, "201", null, manha).copy(paragens = listOf(ParagemEtapa(null, "Origem", 38.70, -9.14, manha)))))
        assertTrue(http.pedidos.isEmpty())
    }

    @Test fun falhaDaFonteDaNulo() = runTest {
        val http = HttpPorUrl("stoptimes" to listOf({ Resposta(503, "") }))
        val etapa = etapaEmVeiculo("pt-Carris_3803", "201", "Cais Sodré", manha)
        assertNull(repo(http).proximasPartidas(etapa))
    }

    @Test fun paragemSemServicoNaoFicaIndisponivel() = runTest {
        val r = repo(HttpPorUrl("arrivals" to listOf({ Resposta(404, "[]") })))
        r.chegadas(terminal).test {
            val e = awaitItem()
            assertEquals(emptyList<Chegada>(), e.chegadas)
            assertFalse(e.tempoRealIndisponivel); assertFalse(e.semLigacao)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test fun cacheSoComChegadasPassadasNaoMostraAHoraAntiga() = runTest {
        repo(HttpPorUrl("arrivals" to listOf({ Resposta(200, fixture("cm-arrivals-060419.json")) }))).atualizarGuardadas(terminal, manha)
        val falha = HttpPorUrl("arrivals" to listOf({ Resposta(503, "") }))
        val depois = Repositorio(bd, CarrisMetropolitana(falha), Transitous(falha), GeoApi(falha), relogio = { manha.plusSeconds(86_400) })
        depois.chegadas(terminal).test {
            val e = awaitItem()
            assertTrue(e.tempoRealIndisponivel); assertNull(e.atualizadoEm); assertTrue(e.chegadas.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    // A 3708 na 060419 com o veículo T1 em 020002 (a paragem antes, no cm-pattern-completo.json): a 1 paragem.
    private fun chegadaJson(viagem: String = "T1", padrao: String = "3708_0_1", em: Instant = manha) =
        """[{"line_id":"3708","headsign":"Lisboa (C. Sodré)","scheduled_arrival_unix":${em.epochSecond + 600},""" +
            """"estimated_arrival_unix":${em.epochSecond + 660},"trip_id":"$viagem","pattern_id":"[YA15B]$padrao"}]"""

    private fun veiculoJson(viagem: String = "T1", padrao: String = "3708_0_1", em: Instant = manha) =
        """[{"id":"[YA15B]2261","line_id":"3708","lat":38.7,"lon":-9.1,"timestamp":${em.minusSeconds(10).toEpochMilli()},""" +
            """"trip_id":"$viagem","stop_id":"020002","pattern_id":"[PL3CL][YA15B]$padrao","current_status":"IN_TRANSIT_TO"}]"""

    // O 3708_0_1 com duas versões: a de 15/11 passa em 020002 antes da 060419; a de 16/11 só tem a 060419.
    private val VERSOES_DA_MADRUGADA = """[
     {"id":"3708_0_1","shape_id":"F1","valid_on":["20261115"],"path":[{"stop_id":"020002","stop_sequence":1},{"stop_id":"060419","stop_sequence":2}],
      "trips":[{"schedule":[{"stop_id":"020002","stop_sequence":1,"arrival_time":"24:20:00"},{"stop_id":"060419","stop_sequence":2,"arrival_time":"24:30:00"}]}]},
     {"id":"3708_0_1","shape_id":"F2","valid_on":["20261116"],"path":[{"stop_id":"060419","stop_sequence":1}],
      "trips":[{"schedule":[{"stop_id":"060419","stop_sequence":1,"arrival_time":"08:00:00"}]}]}]"""

    private fun httpAoVivo(vararg extra: Pair<String, List<() -> Resposta>>) = HttpPorUrl(
        *extra, "arrivals" to listOf({ Resposta(200, chegadaJson()) }), "vehicles" to listOf({ Resposta(200, veiculoJson()) }),
        "patterns" to listOf({ Resposta(200, fixture("cm-pattern-completo.json")) }),
    )

    // As leituras que precisam dos veículos correm no relógio de verdade (runBlocking, Dispatchers.Default): converter os veículos
    // sai do relógio do teste, que saltava logo para o fim do PRAZO_SITUACAO.
    @Test fun situacaoDaParagemDizAsParagensEmFalta() = runBlocking {
        val c = (repo(httpAoVivo()).chegadasComSituacao(terminal) as Resultado.Ok).valor.single()
        assertEquals(1, c.paragensEmFalta)
    }

    @Test fun veiculosSaoUmaLeituraParaTodos() = runBlocking {
        val http = httpAoVivo()
        val r = repo(http)
        r.chegadasComSituacao(terminal)
        r.chegadasComSituacao(RefParagem(Fonte.CM, "060451"))
        r.veiculos().first()
        assertEquals(1, http.pedidos.count { "vehicles" in it })
    }

    @Test fun padraoPedeSeUmaVezESoComVeiculoCandidato() = runBlocking {
        var agora = manha
        // Um veículo de outra viagem e de outro percurso: nenhuma chegada o pode ter, o percurso não se pede.
        val semCandidato = httpAoVivo("vehicles" to listOf({ Resposta(200, veiculoJson(viagem = "T8", padrao = "9999_0_1")) }))
        repo(semCandidato) { agora }.chegadasComSituacao(terminal)
        assertEquals(0, semCandidato.pedidos.count { "patterns" in it })
        val http = httpAoVivo()
        val r = repo(http) { agora }
        r.chegadasComSituacao(terminal)
        agora = manha.plusSeconds(21)
        r.chegadasComSituacao(terminal)
        assertEquals(2, http.pedidos.count { "arrivals" in it })
        assertEquals(1, http.pedidos.count { "patterns" in it })
    }

    @Test fun noMaximoTresPadroesNovosPorLeitura() = runBlocking {
        var agora = manha
        val chegadas = (1..5).joinToString(",", "[", "]") { chegadaJson("T$it", "P${it}_0_1").removeSurrounding("[", "]") }
        val veiculos = (1..5).joinToString(",", "[", "]") { veiculoJson("T$it", "P${it}_0_1").removeSurrounding("[", "]") }
        val http = HttpPorUrl(
            "arrivals" to listOf({ Resposta(200, chegadas) }), "vehicles" to listOf({ Resposta(200, veiculos) }),
            "patterns" to listOf({ Resposta(200, fixture("cm-pattern-completo.json")) }),
        )
        val r = repo(http) { agora }
        val padroes = { http.pedidos.count { "patterns" in it } }
        r.chegadasComSituacao(terminal)
        assertEquals(3, padroes())
        agora = manha.plusSeconds(21)
        r.chegadasComSituacao(terminal)
        assertEquals(5, padroes())
        agora = manha.plusSeconds(42)
        r.chegadasComSituacao(terminal)
        assertEquals(5, padroes())
    }

    @Test fun doisPedidosAoMesmoTempoAMesmaParagemFazemUm() = runTest {
        val aoVivo = httpAoVivo()
        val http = object : Http {
            override suspend fun get(url: String): Resposta {
                if ("arrivals" in url) delay(1_000)
                return aoVivo.get(url)
            }
        }
        val r = repo(http)
        val a = async { r.chegadasComSituacao(terminal) }
        val b = async { r.chegadasComSituacao(terminal) }
        val ra = a.await()
        assertEquals(1, aoVivo.pedidos.count { "arrivals" in it })
        assertTrue(ra is Resultado.Ok)
        assertEquals(ra, b.await())
    }

    @Test fun ultimaSituacaoGanhaAsGuardadasAoAbrirEDepoisDeUmaFalha() = runTest {
        var agora = manha
        val r = repo(httpAoVivo("arrivals" to listOf({ Resposta(200, chegadaJson()) }, { throw IOException("sem rede") }))) { agora }
        withContext(Dispatchers.Default) { r.chegadasComSituacao(terminal) }
        agora = manha.plusSeconds(30)
        r.chegadas(terminal).test {
            val aoAbrir = awaitItem()
            assertEquals(1, aoAbrir.chegadas.single().paragensEmFalta)
            assertEquals(manha, aoAbrir.atualizadoEm)
            val depoisDaFalha = awaitItem()
            assertEquals(1, depoisDaFalha.chegadas.single().paragensEmFalta)
            assertTrue(depoisDaFalha.semLigacao)
            cancelAndIgnoreRemainingEvents()
        }
        // Com mais de 2 min, ou guardada "no futuro" (o relógio andou para trás), já não serve: ficam as guardadas.
        for (t in listOf(manha.plusSeconds(121), manha.minusSeconds(60))) {
            agora = t
            r.chegadas(terminal).test {
                assertNull(awaitItem().chegadas.single().paragensEmFalta)
                cancelAndIgnoreRemainingEvents()
            }
        }
    }

    @Test fun veiculosOuPadroesEmBaixoMostramAsChegadas() = runTest {
        for ((emBaixo, codigo) in listOf("vehicles" to 503, "patterns" to 404)) {
            // Sem nada guardado: o 1.º item é o da leitura.
            bd.locais().apagarDadosPessoais()
            repo(httpAoVivo(emBaixo to listOf({ Resposta(codigo, "") }))).chegadas(terminal).test {
                val e = awaitItem()
                assertNull(e.chegadas.single().paragensEmFalta)
                assertFalse(e.semLigacao)
                assertFalse(e.tempoRealIndisponivel)
                cancelAndIgnoreRemainingEvents()
            }
        }
    }

    // O fake prende mesmo a linha de execução e não liga ao cancelamento, como o execute() do OkHttp: com o prazo à volta da
    // chamada, as chegadas ficavam aqui presas, e é o timeout deste @Test que o apanha.
    @Test(timeout = 30_000)
    fun veiculosSemRespostaNaoSeguramAsChegadas() {
        val solta = CountDownLatch(1)
        try {
            runTest {
                var agora = manha
                val aoVivo = httpAoVivo()
                val http = object : Http {
                    override suspend fun get(url: String): Resposta {
                        // Com limite: se a regressão voltar, o teste falha mas a linha não fica presa para sempre.
                        if ("vehicles" in url && solta.count > 0) withContext(Dispatchers.IO) { solta.await(60, TimeUnit.SECONDS) }
                        return aoVivo.get(url)
                    }
                }
                val r = repo(http) { agora }
                val c = (r.chegadasComSituacao(terminal) as Resultado.Ok).valor.single()
                assertEquals(PRAZO_SITUACAO.toMillis(), testScheduler.currentTime)
                assertNull(c.paragensEmFalta)
                // A leitura cortada não fica guardada: a seguinte, já com resposta (no relógio de verdade), traz a situação.
                solta.countDown()
                agora = manha.plusSeconds(21)
                val depois = withContext(Dispatchers.Default) { r.chegadasComSituacao(terminal) }
                assertEquals(1, (depois as Resultado.Ok).valor.single().paragensEmFalta)
            }
        } finally {
            solta.countDown()
        }
    }

    @Test fun apagarDadosEsqueceASituacao() = runTest {
        val r = repo(httpAoVivo("arrivals" to listOf({ Resposta(200, chegadaJson()) }, { throw IOException("sem rede") })))
        r.chegadasComSituacao(terminal)
        r.apagarDadosDoTelemovel()
        r.chegadas(terminal).test {
            val e = awaitItem()
            assertTrue(e.chegadas.isEmpty())
            assertNull(e.atualizadoEm)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test fun padraoDeMadrugadaUsaODiaDeServicoAnterior() = runBlocking {
        val madrugada = Instant.parse("2026-11-16T00:30:00Z") // 00:30 em Lisboa: ainda o dia de serviço de 15/11
        val http = HttpPorUrl(
            "arrivals" to listOf({ Resposta(200, chegadaJson(em = madrugada)) }),
            "vehicles" to listOf({ Resposta(200, veiculoJson(em = madrugada)) }),
            "patterns" to listOf({ Resposta(200, VERSOES_DA_MADRUGADA) }),
        )
        val c = (repo(http) { madrugada }.chegadasComSituacao(terminal) as Resultado.Ok).valor.single()
        assertEquals(1, c.paragensEmFalta) // com a versão de 16/11, sem a 020002, seria null
    }

    @Test fun formaDoPadraoPedeUmaVezESemFormaDaNulo() = runTest {
        val http = HttpPorUrl(
            "patterns" to listOf({ Resposta(200, fixture("cm-pattern-completo.json")) }),
            "shapes" to listOf({ Resposta(200, fixture("cm-shape.json")) }),
        )
        val r = repo(http)
        val forma = r.formaDoPadrao("3708_0_1")
        assertTrue(forma.orEmpty().isNotEmpty())
        assertEquals(forma, r.formaDoPadrao("3708_0_1"))
        assertEquals(1, http.pedidos.count { "patterns" in it })
        assertEquals(1, http.pedidos.count { "shapes" in it })
        val semForma = HttpPorUrl("patterns" to listOf({ Resposta(200, fixture("cm-pattern-completo.json")) }), "shapes" to listOf({ Resposta(404, "") }))
        assertNull(repo(semForma).formaDoPadrao("3708_0_1"))
    }

    @Test fun cmNaZonaDeixaDeForaAsParagensSemLinhas() = runTest {
        bd.paragens().guardar(listOf(
            ParagemEntidade("CM:1", "CM", "1", "Com linhas", chaveDoNome("Com linhas"), 38.70, -9.14, null, "3708"),
            ParagemEntidade("CM:2", "CM", "2", "Sem linhas", chaveDoNome("Sem linhas"), 38.70, -9.14, null, ""),
        ))
        assertEquals(listOf("CM:1"), bd.paragens().cmNaZona(38.69, -9.15, 38.71, -9.13).map { it.chave })
    }

    @Test fun quemSaiComALeituraDaCarrisEmVooNaoADeitaFora() = runTest {
        val porta = CompletableDeferred<Unit>()
        val pedidos = mutableListOf<String>()
        val http = object : Http {
            override suspend fun get(url: String) = Resposta(404, "")

            override suspend fun enviar(metodo: String, url: String, corpo: String?, cabecalhos: Map<String, String>): Resposta {
                pedidos += url
                // Como o OkHttp, que não pára a meio: o pedido acaba mesmo que quem o fez seja cancelado.
                withContext(NonCancellable) { porta.await() }
                return Resposta(200, """{"atualizado":1,"veiculos":[]}""")
            }
        }
        val repositorio = Repositorio(
            bd, CarrisMetropolitana(http), Transitous(http), GeoApi(http), relogio = { manha },
            servidor = ServidorParagemCerta(http), interruptores = { Interruptores(carrisAoVivo = true) },
        )
        val a = launch { repositorio.veiculosCarris().first() }
        runCurrent()
        // Outra paragem no ecrã da linha: o fluxo que pediu sai com o pedido em voo e o novo espera a vez.
        a.cancel()
        val b = async { repositorio.veiculosCarris().first() }
        runCurrent()
        porta.complete(Unit)
        assertEquals(emptyList<Veiculo>(), b.await())
        assertEquals(1, pedidos.size)
    }
}
