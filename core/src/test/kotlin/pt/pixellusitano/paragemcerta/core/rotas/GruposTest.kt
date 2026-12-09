package pt.pixellusitano.paragemcerta.core.rotas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pt.pixellusitano.paragemcerta.core.modelo.Etapa
import pt.pixellusitano.paragemcerta.core.modelo.Itinerario
import pt.pixellusitano.paragemcerta.core.modelo.Lugar
import pt.pixellusitano.paragemcerta.core.modelo.Modo
import pt.pixellusitano.paragemcerta.core.modelo.ParagemEtapa
import pt.pixellusitano.paragemcerta.core.modelo.TipoLugar
import java.time.Instant

class GruposTest {
    private val t0 = Instant.parse("2026-12-10T18:00:00Z")
    private fun min(m: Int) = t0.plusSeconds(m * 60L)
    private val sitio = Lugar("X", 38.7, -9.2, TipoLugar.PARAGEM)

    private fun aPe(de: Int, ate: Int) = Etapa(true, Modo.OUTRO, null, null, null, sitio, sitio, min(de), min(ate), min(de), false, 0, emptyList(), null)
    private fun veiculo(linha: String, de: String?, para: String?, parte: Int, chega: Int, modo: Modo = Modo.AUTOCARRO) = Etapa(
        false, modo, linha, linha, "Fim", sitio, sitio, min(parte), min(chega), min(parte), false, 0, emptyList(), null,
        paragens = listOf(ParagemEtapa(de, "De", 38.7, -9.2, min(parte)), ParagemEtapa(para, "Para", 38.7, -9.2, min(chega))),
    )
    private fun rota(vararg etapas: Etapa) =
        Itinerario(etapas.toList(), etapas.first().partida, etapas.last().chegada, (etapas.count { !it.aPe } - 1).coerceAtLeast(0))
    private fun List<List<Itinerario>>.linhas() = map { g -> g.map { r -> r.emVeiculo.joinToString("+") { it.linhaNome!! } } }

    @Test fun linhasComAsMesmasParagensFicamNumCartaoPorHora() {
        val lista = listOf(
            rota(veiculo("1103", "P10", "Goa", 10, 22)), rota(veiculo("1502", "P9", "Goa", 10, 24)),
            rota(veiculo("1103", "P10", "Goa", 45, 57)), rota(veiculo("1107", "P10", "Goa", 30, 42)),
        )
        assertEquals(listOf(listOf("1103", "1107", "1103"), listOf("1502")), agrupar(lista).linhas())
    }

    @Test fun soSeJuntamComTodasAsParagensIguais() {
        val metro = veiculo("Az", "A", "B", 20, 30)
        val lista = listOf(
            rota(veiculo("2755", "L", "A", 0, 15), metro), rota(veiculo("2776", "L", "A", 5, 18), metro),
            rota(veiculo("2762", "L", "Z", 6, 18), metro), // sai noutra paragem
            rota(veiculo("2755", "L", "A", 0, 15)), // sem o metro
        )
        assertEquals(listOf(listOf("2755+Az", "2776+Az"), listOf("2762+Az"), listOf("2755")), agrupar(lista).linhas())
    }

    @Test fun aMesmaPartidaNaoSeRepete() {
        val r = rota(veiculo("1103", "P10", "Goa", 10, 22))
        assertEquals(1, agrupar(listOf(r, r.copy(partida = min(8)), r)).single().size)
    }

    @Test fun semParagensConhecidasOuSoAPeFicamSozinhas() {
        val lista = listOf(rota(aPe(0, 20)), rota(aPe(0, 25)), rota(veiculo("1", null, "B", 0, 9)), rota(veiculo("1", null, "B", 10, 19)))
        assertEquals(4, agrupar(lista).size)
    }

    @Test fun oIntercidadesNaoSeJuntaAosUrbanos() {
        val lista = listOf(rota(veiculo("IC", "SA", "OR", 0, 7)), rota(veiculo("Linha da Azambuja", "SA", "OR", 5, 13)), rota(veiculo("Linha de Sintra", "SA", "OR", 9, 17)))
        assertEquals(listOf(listOf("IC"), listOf("Linha da Azambuja", "Linha de Sintra")), agrupar(lista).linhas())
    }

    @Test fun oCartaoMostraAPrimeiraAChegarOuAUltimaQueAindaDa() {
        val lenta = rota(veiculo("1", "A", "B", 0, 30))
        val rapida = rota(veiculo("2", "A", "B", 5, 20))
        val ultima = rota(veiculo("1", "A", "B", 15, 45))
        assertEquals(rapida, listOf(lenta, rapida, ultima).principal(chegarAs = false))
        assertEquals(ultima, listOf(lenta, rapida, ultima).principal(chegarAs = true))
    }

    @Test fun asPartidasQueJaSairamSaemDoCartao() {
        val (a, b, c) = listOf(10, 20, 30).map { rota(aPe(it - 5, it), veiculo("1", "A", "B", it, it + 9)) }
        assertEquals(listOf(b, c), listOf(a, b, c).porPartir(min(15))) // a caminho da paragem, a das 20 ainda conta
        assertEquals(listOf(c), listOf(a, b, c).porPartir(min(40)))
    }

    @Test fun oCartaoDeUmaRotaAchaSeMesmoDepoisDeElaSair() {
        val aberta = rota(aPe(0, 10), veiculo("1", "A", "B", 10, 19))
        val grupos = listOf(listOf(rota(veiculo("9", "C", "D", 0, 9))), listOf(rota(veiculo("1", "A", "B", 20, 29))), listOf(rota(aPe(0, 30))))
        assertEquals(grupos[1], grupos.doCartaoDe(aberta))
        assertEquals(emptyList<Itinerario>(), grupos.doCartaoDe(rota(aPe(0, 31))))
    }

    @Test fun oAtrasoNaoMudaAPartida() {
        val r = rota(veiculo("1", "A", "B", 10, 19))
        val atrasada = r.copy(etapas = r.etapas.map { it.copy(partida = min(14), aoVivo = true) })
        assertTrue(r.mesmaPartida(atrasada))
        assertFalse(r.mesmaPartida(rota(veiculo("1", "A", "B", 20, 29))))
    }

    // ---- melhor para ti ----

    private fun linha(nome: String, vezes: Int, modo: Modo = Modo.AUTOCARRO) = Razao.Linha(nome, vezes, modo)

    private val direta1103 = rota(aPe(0, 10), veiculo("1103", "A", "B", 10, 25))
    private val direta1502 = rota(aPe(0, 2), veiculo("1502", "C", "D", 3, 22))
    private val comMetro = rota(veiculo("751", "E", "F", 0, 8), veiculo("Az", "F", "G", 10, 20))
    private fun feita(vararg l: String, transbordos: Int = l.size - 1, aPe: Int = 12) = ViagemFeita(l.toList(), transbordos, aPe)

    @Test fun aLinhaQueMaisUsasteGanha() {
        val lista = listOf(comMetro, direta1502, direta1103)
        val feitas = listOf(feita("1103"), feita("1103"), feita("1502"), feita("1103", "Az"))
        assertEquals(direta1103 to linha("1103", 3), melhorParaTi(lista, feitas, false))
    }

    @Test fun comMenosDeTresViagensOuUmaSoRotaNaoAdivinha() {
        assertNull(melhorParaTi(listOf(comMetro, direta1103), List(2) { feita("1103") }, false))
        assertNull(melhorParaTi(listOf(direta1103), List(5) { feita("1103") }, false))
    }

    @Test fun nuncaUmaRotaQueChegaMuitoMaisTarde() {
        val tarde = rota(veiculo("1103", "A", "B", 10, 40)) // a outra chega 18 min antes
        val feitas = List(4) { feita("1103", transbordos = 1) }
        assertNull(melhorParaTi(listOf(direta1502, tarde), feitas, false))
        // Para chegar a uma hora conta a saída: a que sai 10 min antes da última ainda serve.
        assertEquals(tarde to linha("1103", 4), melhorParaTi(listOf(direta1502, tarde), feitas, true))
    }

    @Test fun umaLinhaComumATodasNaoERazao() {
        val outra = rota(veiculo("735", "H", "F", 0, 9), veiculo("Az", "F", "G", 10, 20))
        assertNull(melhorParaTi(listOf(comMetro, outra), List(5) { feita("Az", transbordos = 1) }, false))
    }

    @Test fun osHabitosContamQuandoALinhaENova() {
        val semTransbordos = List(3) { feita("X") } + feita("Y", "Z")
        assertEquals(direta1502 to Razao.SemTransbordos, melhorParaTi(listOf(comMetro, direta1502), semTransbordos, false))
        val poucoAPe = List(3) { feita("X", "Y", aPe = 4) }
        assertEquals(direta1502 to Razao.PoucoAPe, melhorParaTi(listOf(direta1103, direta1502), poucoAPe, false))
    }

    @Test fun aLinhaHabitualContaMesmoSemSerAPrincipalDoCartao() {
        val a753 = rota(veiculo("753", "M", "A", 0, 15))
        val b783 = rota(veiculo("783", "N", "A", 2, 18))
        val feitas = List(10) { feita("723") } + List(2) { feita("783") }
        fun melhor(chega723: Int) = melhorParaTi(listOf(a753, b783), feitas, false, listOf(listOf(a753, rota(veiculo("723", "M", "A", 6, chega723))), listOf(b783)))
        assertEquals(a753 to linha("723", 10), melhor(21))
        assertEquals(b783 to linha("783", 2), melhor(40)) // a 723 só chega 25 min depois
    }

    @Test fun nuncaUmaRotaComMuitoMaisAPeDoQueOCostume() {
        val direta = rota(aPe(0, 15), veiculo("Am", "A", "B", 15, 22), aPe(22, 36))
        val comTransbordo = rota(aPe(0, 4), veiculo("709", "C", "D", 4, 14), veiculo("Vd", "D", "E", 16, 28), aPe(28, 32))
        // Quem anda 5 min não leva com 29: fica a de 8 min, apesar do transbordo.
        assertEquals(comTransbordo to Razao.PoucoAPe, melhorParaTi(listOf(comTransbordo, direta), List(3) { feita("X", aPe = 5) }, false))
        assertEquals(direta to Razao.SemTransbordos, melhorParaTi(listOf(comTransbordo, direta), List(3) { feita("X", aPe = 25) }, false))
    }

    @Test fun noEmpateGanhaAViagemDeSempreEDepoisAComMenosTransbordos() {
        val porVoltas = rota(veiculo("Vm", "A", "B", 0, 5), veiculo("Az", "B", "C", 6, 12), veiculo("728", "C", "D", 14, 30))
        val comUm = rota(veiculo("760", "A", "C", 0, 12), veiculo("728", "C", "D", 14, 31))
        val outra = rota(veiculo("500", "Z", "D", 0, 29))
        assertEquals(comUm to linha("728", 5), melhorParaTi(listOf(porVoltas, comUm, outra), List(5) { feita("728") }, false))
        assertEquals(porVoltas, melhorParaTi(listOf(comUm, porVoltas, outra), List(5) { feita("Vm", "Az", "728") }, false)?.first)
    }

    @Test fun aViagemDeSempreGanhaAUmaLinhaUsadaNoutrosSitios() {
        val deSempre = rota(veiculo("728", "B", "S", 0, 20), veiculo("Az", "S", "M", 22, 35))
        val comVerde = rota(veiculo("751", "B", "A", 2, 12), veiculo("Vd", "A", "M", 14, 33))
        val feitas = List(6) { feita("728", "Az") } + List(8) { feita("Vd") }
        assertEquals(deSempre, melhorParaTi(listOf(comVerde, deSempre), feitas, false)?.first)
    }

    @Test fun nuncaUmaRotaComMuitoMaisTransbordosDoQueOCostume() {
        val voltas = rota(veiculo("751", "B", "A", 0, 5), veiculo("C", "A", "X", 6, 12), veiculo("Vd", "X", "Y", 13, 20), veiculo("Az", "Y", "M", 22, 32))
        val simples = rota(veiculo("728", "B", "S", 0, 18), veiculo("Az", "S", "M", 20, 33))
        assertNull(melhorParaTi(listOf(voltas, simples), List(5) { feita("Vd") }, false))
    }

    @Test fun oIntercidadesNaoContaParaOLimiteDeTempo() {
        val ic = rota(veiculo("IC", "OR", "VF", 0, 10, Modo.COMBOIO))
        val habitual = rota(veiculo("2331", "A", "B", 5, 28))
        val outra = rota(veiculo("2332", "C", "D", 5, 24))
        assertEquals(habitual to linha("2331", 5), melhorParaTi(listOf(ic, outra, habitual), List(5) { feita("2331") }, false))
    }

    @Test fun oIntercidadesNuncaSeSugereNemSeAprende() {
        val urbano = rota(veiculo("Linha da Azambuja", "SA", "OR", 0, 10, Modo.COMBOIO))
        val ic = rota(veiculo("IC", "SA", "OR", 5, 12, Modo.COMBOIO))
        assertEquals(ViagemFeita(emptyList(), 0, 0), ic.comoViagemFeita())
        assertNull(melhorParaTi(listOf(urbano, ic), List(3) { feita("IC") }, false))
        assertNull(melhorParaTi(listOf(ic, ic.copy(partida = min(1))), List(3) { feita("IC") }, false))
    }

    @Test fun oQueSeGuardaNaoTemSitiosNemHoras() {
        assertEquals(ViagemFeita(listOf("1103"), 0, 10), direta1103.comoViagemFeita())
    }
}
