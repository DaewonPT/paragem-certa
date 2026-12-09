package pt.pixellusitano.paragemcerta.core.rotas

import kotlinx.serialization.Serializable
import pt.pixellusitano.paragemcerta.core.modelo.Itinerario
import pt.pixellusitano.paragemcerta.core.modelo.Modo
import java.time.Duration

/** O que a app aprende com uma viagem começada: nem os sítios nem as horas. */
@Serializable
data class ViagemFeita(val linhas: List<String>, val transbordos: Int, val aPeMin: Int)

// Na CP estes nomes são o tipo de comboio, não a linha: o "U" é de Cascais e também de Ermesinde.
private val TIPOS_DE_COMBOIO = COM_BILHETE_PROPRIO + setOf("IR", "R", "U")

private val Itinerario.linhasComNome: List<Pair<String, Modo>>
    get() = emVeiculo.filterNot { it.modo == Modo.COMBOIO && it.linhaNome in TIPOS_DE_COMBOIO }.mapNotNull { e -> e.linhaNome?.let { it to e.modo } }

fun Itinerario.comoViagemFeita() = ViagemFeita(linhasComNome.map { it.first }, transbordos, tempoAPe.toMinutes().toInt())

/** Porque é que uma rota é a "melhor para ti": sempre uma razão que as outras não têm. */
sealed interface Razao {
    data class Linha(val nome: String, val vezes: Int, val modo: Modo) : Razao
    data object SemTransbordos : Razao
    data object PoucoAPe : Razao
}

const val MIN_VIAGENS = 3
private const val MIN_NA_LINHA = 2
private const val POUCO_A_PE_MIN = 8
private const val MAIS_A_PE_MIN = 5L
private val PERDA_MAXIMA: Duration = Duration.ofMinutes(10)

private class Candidata(val rota: Itinerario, val razao: Razao.Linha, val iguais: Int)

/**
 * A rota da [lista] mais parecida com as [feitas], e porquê; null com menos de 3 viagens, com uma só rota ou sem nada que a distinga.
 * Nunca uma que chegue mais de 10 min depois da primeira (para chegar a uma hora, que saia mais de 10 min antes da última), que faça
 * andar bem mais a pé ou trocar mais vezes do que o costume, ou que peça um bilhete à parte. [grupos]: as rotas do cartão de cada uma (ver [agrupar]); a
 * linha que costumas apanhar conta mesmo quando a que o cartão mostra é outra.
 */
fun melhorParaTi(
    lista: List<Itinerario>, feitas: List<ViagemFeita>, chegarAs: Boolean, grupos: List<List<Itinerario>> = lista.map { listOf(it) },
): Pair<Itinerario, Razao>? {
    if (feitas.size < MIN_VIAGENS || lista.size < 2) return null
    fun semOutroBilhete(r: Itinerario) = r.emVeiculo.none { it.linhaNome in COM_BILHETE_PROPRIO }
    val contam = lista.filter(::semOutroBilhete).ifEmpty { return null }
    val limite = if (chegarAs) contam.maxOf { it.partida } - PERDA_MAXIMA else contam.minOf { it.chegada } + PERDA_MAXIMA
    fun aTempo(r: Itinerario) = semOutroBilhete(r) && if (chegarAs) r.partida >= limite else r.chegada <= limite
    val aPeHabitual = feitas.map { it.aPeMin }.sorted()[feitas.size / 2]
    val transbordosHabituais = feitas.map { it.transbordos }.sorted()[feitas.size / 2]
    val noTempo = contam.filter(::aTempo)
    val aPeAceitavel = maxOf(Duration.ofMinutes(aPeHabitual.toLong()), noTempo.minOf { it.tempoAPe }).plusMinutes(MAIS_A_PE_MIN)
    val transbordosAceitaveis = maxOf(transbordosHabituais, noTempo.minOf { it.transbordos }) + 1
    fun serve(r: Itinerario) = aTempo(r) && r.tempoAPe <= aPeAceitavel && r.transbordos <= transbordosAceitaveis
    val boas = lista.filter(::serve)

    val vezes = feitas.flatMap { it.linhas.distinct() }.groupingBy { it }.eachCount()
    // A linha que conta é a mais usada que nem todos os cartões têm: o Metro, comum a todos, não explica nada.
    val doCartao = grupos.map { g -> g.flatMap { r -> r.linhasComNome.map { it.first } }.toSet() }
    val pelaLinha = lista.zip(grupos).mapNotNull { (r, g) ->
        val servem = g.filter(::serve)
        servem.flatMap { it.linhasComNome }.filter { (l, _) -> doCartao.any { l !in it } }.maxByOrNull { (l, _) -> vezes[l] ?: 0 }?.let { (l, modo) ->
            Candidata(r, Razao.Linha(l, vezes[l] ?: 0, modo), iguais = feitas.count { f -> f.linhas.isNotEmpty() && servem.any { it.linhasComNome.map { x -> x.first } == f.linhas } })
        }
    }
    // Primeiro a viagem igual às já feitas; depois a linha mais usada e, no empate, a de menos transbordos.
    pelaLinha.filter { it.razao.vezes >= MIN_NA_LINHA }.maxWithOrNull(compareBy({ it.iguais }, { it.razao.vezes }, { -it.rota.transbordos }))
        ?.let { return it.rota to it.razao }

    val diretas = boas.filter { it.transbordos == 0 && it.emVeiculo.isNotEmpty() }
    if (feitas.count { it.transbordos == 0 } * 3 >= feitas.size * 2 && diretas.isNotEmpty() && lista.any { it.transbordos > 0 }) {
        return diretas.first() to Razao.SemTransbordos
    }
    val aQueAndaMenos = boas.minByOrNull { it.tempoAPe } ?: return null
    if (aPeHabitual <= POUCO_A_PE_MIN && lista.all { it === aQueAndaMenos || it.tempoAPe >= aQueAndaMenos.tempoAPe.plusMinutes(MAIS_A_PE_MIN) }) {
        return aQueAndaMenos to Razao.PoucoAPe
    }
    return null
}
