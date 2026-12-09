package pt.pixellusitano.paragemcerta.ui.rotas

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import pt.pixellusitano.paragemcerta.core.fontes.transitous.TransitousParser
import pt.pixellusitano.paragemcerta.core.modelo.Chegada
import pt.pixellusitano.paragemcerta.core.modelo.Etapa
import pt.pixellusitano.paragemcerta.core.modelo.Filtros
import pt.pixellusitano.paragemcerta.core.modelo.Fonte
import pt.pixellusitano.paragemcerta.core.modelo.Itinerario
import pt.pixellusitano.paragemcerta.core.modelo.Lugar
import pt.pixellusitano.paragemcerta.core.modelo.Modo
import pt.pixellusitano.paragemcerta.core.modelo.Ordem
import pt.pixellusitano.paragemcerta.core.modelo.PlanoRotas
import pt.pixellusitano.paragemcerta.core.modelo.TipoLugar
import pt.pixellusitano.paragemcerta.core.rede.Resultado
import pt.pixellusitano.paragemcerta.core.rotas.Razao
import pt.pixellusitano.paragemcerta.core.rotas.ViagemFeita
import pt.pixellusitano.paragemcerta.core.rotas.etiquetas
import pt.pixellusitano.paragemcerta.core.rotas.ordenar
import pt.pixellusitano.paragemcerta.dados.fixture
import pt.pixellusitano.paragemcerta.ui.inicio.InicioViewModel
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

@OptIn(ExperimentalCoroutinesApi::class)
class RotasViewModelTest {
    private val despachante = StandardTestDispatcher()
    private val pedidos = mutableListOf<Pair<Lugar, Lugar>>()
    private var resposta: Resultado<PlanoRotas> = Resultado.Ok(PlanoRotas(emptyList(), null, null))
    private var respostaPagina: Resultado<PlanoRotas> = Resultado.Ok(PlanoRotas(emptyList(), null, null))
    private val cursoresPedidos = mutableListOf<String?>()
    private val filtros = MutableStateFlow(Filtros())
    private val cais = Lugar("Cais do Sodré", 38.7058, -9.1431, TipoLugar.PARAGEM)
    private val oriente = Lugar("Oriente", 38.7678, -9.0990, TipoLugar.LOCAL)

    private val recentes = mutableListOf<Pair<Lugar, Lugar>>()
    private val filtrosUsados = mutableListOf<Filtros>()
    private val etapasPedidas = mutableListOf<Etapa>()
    private var partidasDaParagem: List<Chegada>? = null
    private var agora = Instant.parse("2026-11-01T09:00:00Z")
    private val horasPedidas = mutableListOf<Instant>()
    private val pedidosAgora = mutableListOf<Pair<Instant, String?>>()

    private fun vm(
        guardados: Flow<Filtros> = filtros,
        planearAgora: (suspend (String?) -> Resultado<PlanoRotas>)? = null,
        proximasPartidas: suspend (Etapa) -> List<Chegada>? = { etapa -> etapasPedidas += etapa; partidasDaParagem },
    ) = RotasViewModel(
        planear = { de, para, hora, _, f, cursor ->
            pedidos += de to para; filtrosUsados += f; cursoresPedidos += cursor; horasPedidas += hora
            if (cursor == null) resposta else respostaPagina
        },
        registarRecente = { de, para -> recentes += de to para },
        linhasComAlerta = { emptySet() },
        filtrosGuardados = guardados,
        guardarFiltros = { filtros.value = it },
        proximasPartidas = proximasPartidas,
        relogio = { agora },
        planearAgora = if (planearAgora == null) null else { _, _, hora, _, cursor ->
            pedidosAgora += hora to cursor
            planearAgora(cursor)
        },
        nomearLugar = { lat, lon -> morada?.let { Lugar(it, lat, lon, TipoLugar.MORADA) } },
        viagensFeitas = { viagens },
    )

    private var viagens = emptyList<ViagemFeita>()

    private var morada: String? = "Rua do Cais 1"

    private fun plano(vararg itinerarios: Itinerario, anterior: String? = null, seguinte: String? = null) =
        Resultado.Ok(PlanoRotas(itinerarios.toList(), anterior, seguinte))

    /** Uma rota só de autocarro da [linha], a sair [partidaMin] minutos depois de agora. */
    private fun rota(linha: String, partidaMin: Long, duracaoMin: Long): Itinerario {
        val parte = agora.plusSeconds(partidaMin * 60)
        val chega = parte.plusSeconds(duracaoMin * 60)
        val etapa = Etapa(
            false, Modo.AUTOCARRO, linha, "id$linha", "Oriente", cais, oriente, parte, chega, parte, false, 0, emptyList(), null,
        )
        return Itinerario(listOf(etapa), parte, chega, 0)
    }

    private fun partida(linha: String, minutos: Long) = Chegada(
        Fonte.TRANSITOUS, "id$linha", linha, "Oriente", Instant.parse("2026-11-01T09:00:00Z").plusSeconds(minutos * 60), null, null, null,
        Modo.AUTOCARRO, null, null,
    )

    @Before fun antes() = Dispatchers.setMain(despachante)
    @After fun depois() = Dispatchers.resetMain()

    @Test fun muitoPertoNaoPlaneia() = runTest(despachante) {
        val vm = vm()
        vm.definirOrigem(cais)
        vm.definirDestino(cais.copy(nome = "Ali ao lado", lat = cais.lat + 0.00045)) // uns 50 m a norte
        advanceUntilIdle()
        assertEquals(EstadoRotas.Vazias(Motivo.MUITO_PERTO), vm.estado.value)
        assertTrue(pedidos.isEmpty())
    }

    @Test fun semPosicaoPedeOrigem() = runTest(despachante) {
        val vm = vm()
        vm.definirDestino(oriente)
        advanceUntilIdle()
        assertEquals(EstadoRotas.Vazias(Motivo.SEM_ORIGEM), vm.estado.value)
    }

    @Test fun posicaoServeDeOrigem() = runTest(despachante) {
        val vm = vm()
        vm.definirDestino(oriente)
        vm.definirPosicao(cais.lat to cais.lon)
        advanceUntilIdle()
        assertEquals(TipoLugar.POSICAO, pedidos.single().first.tipo)
    }

    @Test fun semLigacoes() = runTest(despachante) {
        val vm = vm()
        vm.definirOrigem(cais)
        vm.definirDestino(oriente)
        advanceUntilIdle()
        assertEquals(EstadoRotas.Vazias(Motivo.SEM_LIGACOES), vm.estado.value)
    }

    @Test fun semRede() = runTest(despachante) {
        resposta = Resultado.Falha(null, false)
        val vm = vm()
        vm.definirOrigem(cais)
        vm.definirDestino(oriente)
        advanceUntilIdle()
        assertEquals(EstadoRotas.Erro(semLigacao = true), vm.estado.value)
    }

    @Test fun rotasComEtiquetas() = runTest(despachante) {
        val dadas = TransitousParser.plano(fixture("transitous-plan.json"))
        resposta = Resultado.Ok(dadas)
        val vm = vm()
        vm.definirOrigem(cais)
        vm.definirDestino(oriente)
        advanceUntilIdle()
        // Por omissão, a mais rápida primeiro (a segunda rota da fixture é a mais demorada); as etiquetas seguem a lista mostrada.
        // A primeira e a terceira são a 210 entre as mesmas paragens, a horas diferentes: um só cartão, com a que chega primeiro.
        val (das0228, outra, das0328) = dadas.itinerarios
        val rotas = listOf(das0228, outra)
        assertEquals(
            EstadoRotas.Prontas(
                rotas, etiquetas(rotas), "EARLIER|1793498820", "LATER|1793503740", grupos = listOf(listOf(das0228, das0328), listOf(outra)),
            ),
            vm.estado.value,
        )
        assertEquals(1, pedidos.size)
    }

    @Test fun aChegarAUmaHoraOCartaoMostraAUltimaQueDa() = runTest(despachante) {
        val dadas = TransitousParser.plano(fixture("transitous-plan.json"))
        resposta = Resultado.Ok(dadas)
        val vm = vm()
        vm.definirOrigem(cais)
        vm.definirHora(TipoHora.CHEGAR, LocalTime.of(4, 0))
        vm.definirDestino(oriente)
        advanceUntilIdle()
        assertTrue(dadas.itinerarios[2] in (vm.estado.value as EstadoRotas.Prontas).itinerarios)
        assertFalse(dadas.itinerarios[0] in (vm.estado.value as EstadoRotas.Prontas).itinerarios)
    }

    @Test fun melhorParaTiVaiParaAFrente() = runTest(despachante) {
        val dadas = TransitousParser.plano(fixture("transitous-plan.json"))
        val devagar = dadas.itinerarios[1]
        // A 208 é a mais demorada: só vai à frente de quem a costuma apanhar, e sem chegar 25 min mais tarde.
        resposta = Resultado.Ok(dadas.copy(itinerarios = listOf(dadas.itinerarios[0], devagar.copy(chegada = dadas.itinerarios[0].chegada.plusSeconds(300)))))
        viagens = List(3) { ViagemFeita(listOf("208"), 0, 4) }
        val vm = vm()
        vm.definirOrigem(cais)
        vm.definirDestino(oriente)
        advanceUntilIdle()
        val prontas = vm.estado.value as EstadoRotas.Prontas
        assertEquals("208", prontas.itinerarios.first().etapas.first { !it.aPe }.linhaNome)
        assertEquals(Razao.Linha("208", 3, Modo.AUTOCARRO), prontas.razao)
        assertEquals(prontas.itinerarios, prontas.grupos.map { it.single() })
        assertEquals(etiquetas(prontas.itinerarios), prontas.etiquetas)
    }

    @Test fun cartaoJuntaAsPartidasDasSuasLinhas() = runTest(despachante) {
        val dadas = TransitousParser.plano(fixture("transitous-plan.json"))
        val (a, _, b) = dadas.itinerarios
        val outraLinha = b.copy(etapas = b.etapas.map { it.copy(linhaNome = it.linhaNome?.let { "208" }) })
        resposta = Resultado.Ok(dadas.copy(itinerarios = listOf(a, outraLinha)))
        val vm = vm(proximasPartidas = { e -> listOf(partida(e.linhaNome!!, if (e.linhaNome == "210") 4 else 2), partida(e.linhaNome!!, 30)) })
        vm.definirOrigem(cais)
        vm.definirDestino(oriente)
        advanceUntilIdle()
        val prontas = vm.estado.value as EstadoRotas.Prontas
        assertEquals(1, prontas.itinerarios.size)
        assertEquals(listOf("208" to 2L, "210" to 4L), prontas.partidas.getValue(0).take(2).map { it.linhaNome to Duration.between(Instant.parse("2026-11-01T09:00:00Z"), it.programada).toMinutes() })
        assertEquals(3, prontas.partidas.getValue(0).size)
    }

    @Test fun rotasOrdenadasPelaPreferencia() = runTest(despachante) {
        val dadas = TransitousParser.plano(fixture("transitous-plan.json"))
        resposta = Resultado.Ok(dadas)
        filtros.value = Filtros(ordem = Ordem.MENOS_A_PE)
        val vm = vm()
        vm.definirOrigem(cais)
        vm.definirDestino(oriente)
        advanceUntilIdle()
        val rotas = ordenar(dadas.itinerarios.take(2), Ordem.MENOS_A_PE) // a terceira junta-se à primeira
        assertEquals(dadas.itinerarios[1], rotas.first()) // a mais demorada, mas a que anda menos a pé
        assertEquals(rotas, (vm.estado.value as EstadoRotas.Prontas).itinerarios)
        assertEquals(etiquetas(rotas), (vm.estado.value as EstadoRotas.Prontas).etiquetas)
    }

    @Test fun proximasPartidasSoAgora() = runTest(despachante) {
        resposta = Resultado.Ok(TransitousParser.plano(fixture("transitous-plan.json")))
        partidasDaParagem = listOf(partida("210", 3), partida("210", 18))
        val vm = vm()
        vm.definirOrigem(cais)
        vm.definirDestino(oriente)
        advanceUntilIdle()
        val agora = vm.estado.value as EstadoRotas.Prontas
        assertEquals(setOf(0, 1), agora.partidas.keys) // um por cartão (a 210 das 02:28 e a das 03:28 são um só)
        assertEquals(partidasDaParagem, agora.partidas[0])
        val pedidas = etapasPedidas.size
        vm.definirHora(TipoHora.PARTIR, LocalTime.of(10, 0))
        advanceUntilIdle()
        assertTrue((vm.estado.value as EstadoRotas.Prontas).partidas.isEmpty())
        assertEquals(pedidas, etapasPedidas.size) // a pedir para mais tarde não se pedem partidas
    }

    @Test fun paragemRepetidaPedeUmaVez() = runTest(despachante) {
        val rotas = TransitousParser.rotas(fixture("transitous-plan.json"))
        // Dois cartões com a mesma primeira etapa em veículo (a da 210, que num deles ainda anda a pé até outro sítio) e um de outra linha.
        val comTransbordo = rotas[0].copy(etapas = rotas[0].etapas + rotas[1].etapas, transbordos = 1)
        resposta = plano(rotas[0], rotas[1], comTransbordo)
        partidasDaParagem = listOf(partida("210", 3))
        val vm = vm()
        vm.definirOrigem(cais)
        vm.definirDestino(oriente)
        advanceUntilIdle()
        assertEquals(listOf("210", "208"), etapasPedidas.map { it.linhaNome })
        assertEquals(setOf(0, 1, 2), (vm.estado.value as EstadoRotas.Prontas).partidas.keys)
    }

    @Test fun partidasQueFalhamNaoEstragamAsRotas() = runTest(despachante) {
        val dadas = TransitousParser.plano(fixture("transitous-plan.json"))
        resposta = Resultado.Ok(dadas)
        partidasDaParagem = null
        val vm = vm()
        vm.definirOrigem(cais)
        vm.definirDestino(oriente)
        advanceUntilIdle()
        val prontas = vm.estado.value as EstadoRotas.Prontas
        assertEquals(2, prontas.itinerarios.size)
        assertTrue(prontas.partidas.isEmpty())
        assertEquals(2, etapasPedidas.size) // pediu-se (uma vez por linha), todos falharam e a lista ficou
        assertFalse(prontas.erroPagina)
    }

    @Test fun maisTardeTrocaAPagina() = runTest(despachante) {
        val rotas = TransitousParser.rotas(fixture("transitous-plan.json"))
        resposta = plano(rotas[0], rotas[1], anterior = "EARLIER|1", seguinte = "LATER|2")
        respostaPagina = plano(rotas[2], anterior = "EARLIER|3", seguinte = null)
        partidasDaParagem = listOf(partida("210", 3))
        val vm = vm()
        vm.definirOrigem(cais)
        vm.definirDestino(oriente)
        advanceUntilIdle()
        assertTrue((vm.estado.value as EstadoRotas.Prontas).partidas.isNotEmpty())
        val pedidasAntes = etapasPedidas.size
        vm.maisTarde()
        advanceUntilIdle()
        assertEquals(listOf(null, "LATER|2"), cursoresPedidos)
        assertEquals(EstadoRotas.Prontas(listOf(rotas[2]), etiquetas(listOf(rotas[2])), "EARLIER|3", null), vm.estado.value)
        assertEquals(pedidasAntes, etapasPedidas.size) // as páginas não pedem partidas
        vm.maisCedo()
        advanceUntilIdle()
        assertEquals(listOf(null, "LATER|2", "EARLIER|3"), cursoresPedidos)
    }

    @Test fun doisToquesSeguidosPedemUmaPagina() = runTest(despachante) {
        val rotas = TransitousParser.rotas(fixture("transitous-plan.json"))
        resposta = plano(rotas[0], anterior = "EARLIER|1", seguinte = "LATER|2")
        respostaPagina = plano(rotas[1], anterior = "EARLIER|3", seguinte = "LATER|4")
        val vm = vm()
        vm.definirOrigem(cais)
        vm.definirDestino(oriente)
        advanceUntilIdle()
        vm.maisTarde()
        assertTrue((vm.estado.value as EstadoRotas.Prontas).aCarregarPagina)
        vm.maisTarde()
        vm.maisCedo()
        advanceUntilIdle()
        assertEquals(listOf(null, "LATER|2"), cursoresPedidos)
        assertFalse((vm.estado.value as EstadoRotas.Prontas).aCarregarPagina)
    }

    @Test fun semPaginaSeguinteNaoPede() = runTest(despachante) {
        val rotas = TransitousParser.rotas(fixture("transitous-plan.json"))
        resposta = plano(rotas[0], anterior = "EARLIER|1", seguinte = null)
        val vm = vm()
        vm.definirOrigem(cais)
        vm.definirDestino(oriente)
        advanceUntilIdle()
        val antes = vm.estado.value
        vm.maisTarde()
        advanceUntilIdle()
        assertEquals(listOf<String?>(null), cursoresPedidos)
        assertEquals(antes, vm.estado.value)
    }

    @Test fun falhaNaPaginaMantemAsRotas() = runTest(despachante) {
        val rotas = TransitousParser.rotas(fixture("transitous-plan.json"))
        resposta = plano(rotas[0], rotas[1], anterior = null, seguinte = "LATER|2")
        respostaPagina = Resultado.Falha(null, false)
        val vm = vm()
        vm.definirOrigem(cais)
        vm.definirDestino(oriente)
        advanceUntilIdle()
        val antes = vm.estado.value as EstadoRotas.Prontas
        vm.maisTarde()
        advanceUntilIdle()
        assertEquals(antes.copy(erroPagina = true), vm.estado.value)
        // Voltar a tocar tenta outra vez e, se a página chegar, a mensagem desaparece.
        respostaPagina = plano(rotas[2])
        vm.maisTarde()
        advanceUntilIdle()
        assertEquals(EstadoRotas.Prontas(listOf(rotas[2]), etiquetas(listOf(rotas[2]))), vm.estado.value)
    }

    @Test fun paginaVaziaMantemAsRotasEEscondeOBotao() = runTest(despachante) {
        val rotas = TransitousParser.rotas(fixture("transitous-plan.json"))
        resposta = plano(rotas[0], anterior = "EARLIER|1", seguinte = "LATER|2")
        respostaPagina = plano()
        val vm = vm()
        vm.definirOrigem(cais)
        vm.definirDestino(oriente)
        advanceUntilIdle()
        val antes = vm.estado.value as EstadoRotas.Prontas
        vm.maisTarde()
        advanceUntilIdle()
        assertEquals(antes.copy(seguinte = null), vm.estado.value)
    }

    @Test fun listaDeAgoraComMaisDe10MinProcuraDeNovoAoVoltar() = runTest(despachante) {
        val rotas = TransitousParser.rotas(fixture("transitous-plan.json"))
        resposta = plano(rotas[0], rotas[1], anterior = "EARLIER|1", seguinte = "LATER|2")
        respostaPagina = plano(rotas[2], anterior = "EARLIER|3")
        val vm = vm()
        vm.definirOrigem(cais)
        vm.definirDestino(oriente)
        advanceUntilIdle()
        vm.maisTarde()
        advanceUntilIdle()
        vm.abrir(rotas[0])
        vm.seguir(1)
        vm.preparar(true)
        agora = agora.plus(Duration.ofMinutes(10))
        vm.procurarSeVelha()
        advanceUntilIdle()
        assertEquals(listOf(null, "LATER|2"), cursoresPedidos) // ainda não é velha
        agora = agora.plusSeconds(1)
        vm.procurarSeVelha()
        advanceUntilIdle()
        // De novo desde a primeira página, com a hora de agora; a rota aberta, o autocarro seguido e a preparação ficam.
        assertEquals(listOf(null, "LATER|2", null), cursoresPedidos)
        assertEquals(agora, horasPedidas.last())
        val prontas = vm.estado.value as EstadoRotas.Prontas
        assertEquals("LATER|2", prontas.seguinte)
        assertEquals(2, prontas.itinerarios.size)
        assertEquals(rotas[0], vm.aberto.value)
        assertEquals(1, vm.seguida.value)
        assertTrue(vm.preparar.value)
    }

    @Test fun agoraCorrigidoOrdenaEPartidasPeloIndiceCerto() = runTest(despachante) {
        // Já corrigidas: a 1103 sai primeiro mas demora mais, e a lista mostra a 1502 (a mais rápida) à frente.
        val vm = vm(
            planearAgora = { plano(rota("1103", 5, 40), rota("1502", 8, 25)) },
            proximasPartidas = { e -> listOf(partida(e.linhaNome!!, 5)) },
        )
        vm.definirOrigem(cais)
        vm.definirDestino(oriente)
        advanceUntilIdle()
        val prontas = vm.estado.value as EstadoRotas.Prontas
        assertEquals(listOf("1502", "1103"), prontas.itinerarios.map { it.etapas.single().linhaNome })
        assertEquals("1502", prontas.partidas[0]!!.single().linhaNome)
        assertTrue(pedidos.isEmpty())
    }

    @Test fun paginasDeAgoraRepetemAMesmaHora() = runTest(despachante) {
        val vm = vm(planearAgora = { plano(rota("1103", 5, 40), seguinte = "LATER|1") })
        vm.definirOrigem(cais)
        vm.definirDestino(oriente)
        advanceUntilIdle()
        val inicio = agora
        agora = agora.plusSeconds(300)
        vm.maisTarde()
        advanceUntilIdle()
        assertEquals(listOf(inicio to null, inicio to "LATER|1"), pedidosAgora)
    }

    @Test fun horaEscolhidaNaoUsaOTempoReal() = runTest(despachante) {
        val vm = vm(planearAgora = { plano(rota("1103", 5, 40)) })
        vm.definirHora(TipoHora.PARTIR, LocalTime.of(10, 0))
        vm.definirOrigem(cais)
        vm.definirDestino(oriente)
        advanceUntilIdle()
        assertTrue(pedidosAgora.isEmpty())
        assertEquals(1, pedidos.size)
    }

    @Test fun listaComHoraEscolhidaNaoEnvelhece() = runTest(despachante) {
        val vm = vm()
        vm.definirHora(TipoHora.PARTIR, LocalTime.of(18, 0))
        vm.definirOrigem(cais)
        vm.definirDestino(oriente)
        advanceUntilIdle()
        assertEquals(1, pedidos.size)
        agora = agora.plus(Duration.ofHours(3))
        vm.procurarSeVelha()
        advanceUntilIdle()
        assertEquals(1, pedidos.size)
    }

    @Test fun naoPlaneiaAntesDosFiltrosGuardados() = runTest(despachante) {
        val guardados = MutableSharedFlow<Filtros>()
        val vm = vm(guardados)
        vm.definirOrigem(cais)
        vm.definirDestino(oriente)
        advanceUntilIdle()
        assertTrue(pedidos.isEmpty())
        assertEquals(EstadoRotas.ACarregar, vm.estado.value)
        guardados.emit(Filtros(acessivel = true))
        advanceUntilIdle()
        assertEquals(1, pedidos.size)
        assertEquals(Filtros(acessivel = true), filtrosUsados.single())
    }

    @Test fun toquesSeguidosNosFiltrosFazemUmaProcura() = runTest(despachante) {
        val vm = vm()
        vm.definirOrigem(cais)
        vm.definirDestino(oriente)
        runCurrent()
        assertEquals(1, pedidos.size) // ao abrir não se espera
        val escolhas = listOf(
            Filtros(modos = setOf(Modo.METRO)),
            Filtros(modos = setOf(Modo.METRO, Modo.COMBOIO)),
            Filtros(modos = setOf(Modo.METRO, Modo.COMBOIO), menosAPe = true),
        )
        escolhas.forEach { vm.mudarFiltros(it); advanceTimeBy(300) }
        advanceUntilIdle()
        assertEquals(2, pedidos.size)
        assertEquals(escolhas.last(), filtrosUsados.last())
        assertEquals(2, recentes.size)
    }

    @Test fun destinoNovoDuranteAEsperaProcuraJaComOsFiltrosNovos() = runTest(despachante) {
        val vm = vm()
        vm.definirOrigem(cais)
        vm.definirDestino(oriente)
        runCurrent()
        val metro = Filtros(modos = setOf(Modo.METRO))
        vm.mudarFiltros(metro)
        advanceTimeBy(300)
        val alges = Lugar("Algés", 38.7027, -9.2297, TipoLugar.LOCAL)
        vm.definirDestino(alges)
        runCurrent()
        assertEquals(2, pedidos.size)
        assertEquals(alges, pedidos.last().second)
        assertEquals(metro, filtrosUsados.last())
        advanceUntilIdle()
        assertEquals(2, pedidos.size)
    }

    @Test fun posicaoNovaLongeVoltaAPlanear() = runTest(despachante) {
        val vm = vm()
        vm.definirDestino(oriente)
        vm.definirPosicao(38.75 to -9.30) // o último ponto conhecido, de outra terra
        advanceUntilIdle()
        assertEquals(1, pedidos.size)
        vm.definirPosicao(cais.lat to cais.lon) // o fix fresco
        advanceUntilIdle()
        assertEquals(2, pedidos.size)
        assertEquals(cais.lat, pedidos.last().first.lat, 0.0)
        vm.definirPosicao(cais.lat + 0.0002 to cais.lon) // uns 22 m: ruído do GPS
        advanceUntilIdle()
        assertEquals(2, pedidos.size)
    }

    @Test fun recenteDaMinhaPosicaoNaoGuardaCoordenadas() = runTest(despachante) {
        val vm = vm()
        vm.definirDestino(oriente)
        vm.definirPosicao(cais.lat to cais.lon)
        advanceUntilIdle()
        assertEquals(Lugar(MINHA_POSICAO, 0.0, 0.0, TipoLugar.POSICAO), recentes.single().first)
        assertEquals(cais.lat, pedidos.single().first.lat, 0.0)
    }

    @Test fun abrirOutraRotaEsqueceOAutocarroSeguido() = runTest(despachante) {
        val vm = vm()
        val (a, b) = TransitousParser.rotas(fixture("transitous-plan.json"))
        vm.abrir(a)
        vm.seguir(1)
        assertEquals(1, vm.seguida.value)
        vm.abrir(null)
        vm.abrir(b)
        assertNull(vm.seguida.value)
    }

    @Test fun abrirOutraRotaFechaAPreparacaoDaViagem() = runTest(despachante) {
        val vm = vm()
        val (a, b) = TransitousParser.rotas(fixture("transitous-plan.json"))
        vm.abrir(a)
        vm.preparar(true)
        assertEquals(true, vm.preparar.value)
        vm.abrir(null)
        vm.abrir(b)
        assertEquals(false, vm.preparar.value)
    }

    @Test fun trocarDoisLugaresGuardaAHora() = runTest(despachante) {
        val vm = vm()
        vm.definirOrigem(cais)
        vm.definirDestino(oriente)
        vm.definirHora(TipoHora.PARTIR, LocalTime.of(10, 0))
        advanceUntilIdle()
        assertTrue(vm.pedido.value.podeTrocar(comPosicao = false))
        vm.trocar()
        advanceUntilIdle()
        assertEquals(PedidoRotas(oriente, cais, TipoHora.PARTIR, LocalTime.of(10, 0)), vm.pedido.value)
        assertEquals(oriente to cais, pedidos.last())
    }

    @Test fun trocarAMinhaPosicaoFixaOSitioDeAgoraEVoltaAoGps() = runTest(despachante) {
        val vm = vm()
        vm.definirDestino(oriente)
        vm.definirPosicao(cais.lat to cais.lon)
        advanceUntilIdle()
        assertTrue(vm.pedido.value.podeTrocar(vm.comPosicao.value))
        vm.trocar()
        // Até chegar a morada, "Ponto no mapa": os textos da viagem dizem "Chegaste a …".
        assertEquals(InicioViewModel.PONTO_NO_MAPA, vm.pedido.value.destino?.nome)
        advanceUntilIdle()
        assertEquals(oriente, vm.pedido.value.origem)
        assertEquals(Lugar("Rua do Cais 1", cais.lat, cais.lon, TipoLugar.POSICAO), vm.pedido.value.destino)
        assertEquals(oriente, pedidos.last().first)
        assertEquals(cais.lat to cais.lon, pedidos.last().second.let { it.lat to it.lon })
        // O destino ficou o sítio do toque: andar não volta a procurar.
        val feitos = pedidos.size
        vm.definirPosicao(38.75 to -9.30)
        advanceUntilIdle()
        assertEquals(feitos, pedidos.size)
        // Trocar de novo: a partida volta a ser a posição ao vivo, já a nova.
        vm.trocar()
        advanceUntilIdle()
        assertNull(vm.pedido.value.origem)
        assertEquals(oriente, vm.pedido.value.destino)
        assertEquals(38.75, pedidos.last().first.lat, 0.0)
    }

    @Test fun semDestinoOuSemPosicaoNaoTroca() = runTest(despachante) {
        val vm = vm()
        assertFalse(vm.pedido.value.podeTrocar(comPosicao = true))
        vm.trocar()
        assertEquals(PedidoRotas(), vm.pedido.value)
        vm.definirDestino(oriente)
        advanceUntilIdle()
        assertFalse(vm.pedido.value.podeTrocar(comPosicao = false))
        assertFalse(vm.comPosicao.value)
        vm.trocar()
        assertEquals(PedidoRotas(destino = oriente), vm.pedido.value)
        vm.definirPosicao(cais.lat to cais.lon)
        assertTrue(vm.comPosicao.value)
        assertTrue(vm.pedido.value.podeTrocar(vm.comPosicao.value))
    }

    @Test fun chegadaSemMoradaFicaPontoNoMapa() = runTest(despachante) {
        morada = null
        val vm = vm()
        vm.definirDestino(oriente)
        vm.definirPosicao(cais.lat to cais.lon)
        vm.trocar()
        advanceUntilIdle()
        assertEquals(Lugar(InicioViewModel.PONTO_NO_MAPA, cais.lat, cais.lon, TipoLugar.POSICAO), vm.pedido.value.destino)
    }

    @Test fun chegadaDaPosicaoGuardadaPassaUmaVezParaOFixFrescoEFechaARotaAberta() = runTest(despachante) {
        resposta = plano(rota("736", 5, 20))
        val vm = vm()
        vm.definirDestino(oriente)
        vm.posicaoGuardada(41.15 to -8.61) // a última conhecida, de outra terra
        advanceUntilIdle()
        vm.trocar()
        advanceUntilIdle()
        assertEquals(41.15, vm.pedido.value.destino!!.lat, 0.0)
        vm.abrir((vm.estado.value as EstadoRotas.Prontas).itinerarios.first())
        vm.definirPosicao(cais.lat to cais.lon) // o fix fresco
        advanceUntilIdle()
        assertEquals(Lugar("Rua do Cais 1", cais.lat, cais.lon, TipoLugar.POSICAO), vm.pedido.value.destino)
        assertEquals(cais.lat, pedidos.last().second.lat, 0.0)
        assertNull(vm.aberto.value) // a rota aberta ia para o sítio errado
        val feitos = pedidos.size
        vm.definirPosicao(38.75 to -9.30) // depois disso, andar já não muda a chegada
        advanceUntilIdle()
        assertEquals(cais.lat, vm.pedido.value.destino!!.lat, 0.0)
        assertEquals(feitos, pedidos.size)
    }

    @Test fun aoVoltarAoEcraSemUltimaConhecidaAPosicaoDeAntesTambemSeCorrige() = runTest(despachante) {
        val vm = vm()
        vm.definirDestino(oriente)
        vm.definirPosicao(cais.lat to cais.lon) // fix fresco da 1.ª visita
        advanceUntilIdle()
        vm.posicaoGuardada(null) // volta ao ecrã noutro sítio, sem última conhecida
        vm.trocar()
        advanceUntilIdle()
        assertEquals(cais.lat, vm.pedido.value.destino!!.lat, 0.0)
        vm.definirPosicao(38.75 to -9.30) // o fix fresco desta visita
        advanceUntilIdle()
        assertEquals(38.75, vm.pedido.value.destino!!.lat, 0.0)
    }

    @Test fun correcaoDaChegadaCaducaSemFixFresco() = runTest(despachante) {
        val vm = vm()
        vm.definirDestino(oriente)
        vm.posicaoGuardada(cais.lat to cais.lon) // em casa, o GPS frio não responde
        vm.trocar()
        advanceUntilIdle()
        agora = agora.plusSeconds(61) // passou o prazo de 60 s
        vm.posicaoGuardada(38.75 to -9.30) // volta ao ecrã mais tarde, noutro sítio
        vm.definirPosicao(38.75 to -9.30) // este fix já é andar: a chegada fica onde foi fixada
        advanceUntilIdle()
        assertEquals(cais.lat, vm.pedido.value.destino!!.lat, 0.0)
    }

    @Test fun mudarOPedidoAMaoTiraACorrecaoDaChegada() = runTest(despachante) {
        val vm = vm()
        vm.definirDestino(oriente)
        vm.posicaoGuardada(41.15 to -8.61)
        vm.trocar()
        advanceUntilIdle()
        vm.definirOrigem(null) // agora quer ir da posição ao vivo até ao sítio fixado
        vm.definirPosicao(cais.lat to cais.lon)
        advanceUntilIdle()
        assertEquals(41.15, vm.pedido.value.destino!!.lat, 0.0)
    }

    @Test fun comAPartidaNoGpsEAChegadaFixadaTrocarInverteAsDuas() = runTest(despachante) {
        val vm = vm()
        vm.definirDestino(oriente)
        vm.definirPosicao(cais.lat to cais.lon)
        vm.trocar()
        advanceUntilIdle()
        val fixada = vm.pedido.value.destino!!
        vm.definirOrigem(null)
        vm.definirPosicao(38.75 to -9.30)
        advanceUntilIdle()
        vm.trocar()
        advanceUntilIdle()
        assertEquals(fixada, vm.pedido.value.origem)
        assertEquals(38.75 to -9.30, vm.pedido.value.destino!!.let { it.lat to it.lon })
        assertEquals(cais.lat, pedidos.last().first.lat, 0.0)
    }

    @Test fun viagemAteAMinhaPosicaoNaoVaiParaOsRecentes() = runTest(despachante) {
        val vm = vm()
        vm.definirDestino(oriente)
        vm.definirPosicao(cais.lat to cais.lon)
        advanceUntilIdle()
        val antes = recentes.toList()
        vm.trocar()
        advanceUntilIdle()
        assertEquals(TipoLugar.POSICAO, pedidos.last().second.tipo)
        assertEquals(antes, recentes)
    }

    private val lisboa = ZoneId.of("Europe/Lisbon")
    private val nove = ZonedDateTime.of(2026, 11, 1, 9, 0, 0, 0, lisboa)

    @Test fun horaQueJaPassouEAmanha() {
        assertEquals(ZonedDateTime.of(2026, 11, 2, 8, 0, 0, 0, lisboa), proximaOcorrencia(LocalTime.of(8, 0), nove))
        assertEquals(ZonedDateTime.of(2026, 11, 1, 10, 0, 0, 0, lisboa), proximaOcorrencia(LocalTime.of(10, 0), nove))
        // O minuto em curso ainda conta como hoje.
        assertEquals(nove, proximaOcorrencia(LocalTime.of(9, 0), nove.plusSeconds(40)))
    }

    @Test fun lugarNaRota() {
        val l = Lugar("Rua A | B", 38.7, -9.14, TipoLugar.LOCAL)
        assertEquals(l, lugarDaRota(l.paraRota()))
        assertNull(lugarDaRota("sem coordenadas"))
    }

    @Test fun lugarNaRotaRecusaCoordenadasInvalidasENomesEnormes() {
        assertNull(lugarDaRota("X|NaN|NaN"))
        assertNull(lugarDaRota("X|200|0"))
        assertNull(lugarDaRota("X|0|-181"))
        assertNull(lugarDaRota("X|Infinity|0"))
        assertNull(lugarDaRota("a".repeat(501) + "|38.7|-9.14"))
        assertEquals(Lugar("a".repeat(500), 90.0, -180.0, TipoLugar.LOCAL), lugarDaRota("a".repeat(500) + "|90|-180"))
    }
}
