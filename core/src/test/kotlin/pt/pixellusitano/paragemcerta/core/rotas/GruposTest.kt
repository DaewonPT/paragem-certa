package pt.pixellusitano.paragemcerta.core.rotas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
    private fun veiculo(linha: String, de: String?, para: String?, parte: Int, chega: Int) = Etapa(
        false, Modo.AUTOCARRO, linha, linha, "Fim", sitio, sitio, min(parte), min(chega), min(parte), false, 0, emptyList(), null,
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

    // ---- melhor para ti ----

    private val direta1103 = rota(aPe(0, 10), veiculo("1103", "A", "B", 10, 25))
    private val direta1502 = rota(aPe(0, 2), veiculo("1502", "C", "D", 3, 22))
    private val comMetro = rota(veiculo("751", "E", "F", 0, 8), veiculo("Az", "F", "G", 10, 20))
    private fun feita(vararg l: String, transbordos: Int = l.size - 1, aPe: Int = 12) = ViagemFeita(l.toList(), transbordos, aPe)

    @Test fun aLinhaQueMaisUsasteGanha() {
        val lista = listOf(comMetro, direta1502, direta1103)
        val feitas = listOf(feita("1103"), feita("1103"), feita("1502"), feita("1103", "Az"))
        assertEquals(direta1103 to Razao.Linha("1103", 3), melhorParaTi(lista, feitas, false))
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
        assertEquals(tarde to Razao.Linha("1103", 4), melhorParaTi(listOf(direta1502, tarde), feitas, true))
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

    @Test fun oQueSeGuardaNaoTemSitiosNemHoras() {
        assertEquals(ViagemFeita(listOf("1103"), 0, 10), direta1103.comoViagemFeita())
    }
}
