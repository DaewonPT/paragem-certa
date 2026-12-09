package pt.pixellusitano.paragemcerta.core.rotas

import kotlinx.serialization.Serializable
import pt.pixellusitano.paragemcerta.core.modelo.Itinerario
import java.time.Duration

/** O que a app aprende com uma viagem começada: nem os sítios nem as horas. */
@Serializable
data class ViagemFeita(val linhas: List<String>, val transbordos: Int, val aPeMin: Int)

fun Itinerario.comoViagemFeita() = ViagemFeita(emVeiculo.mapNotNull { it.linhaNome }, transbordos, tempoAPe.toMinutes().toInt())

/** Porque é que uma rota é a "melhor para ti": sempre uma razão que as outras não têm. */
sealed interface Razao {
    data class Linha(val nome: String, val vezes: Int) : Razao
    data object SemTransbordos : Razao
    data object PoucoAPe : Razao
}

private const val MIN_VIAGENS = 3
private const val MIN_NA_LINHA = 2
private const val POUCO_A_PE_MIN = 8
private const val DIFERENCA_A_PE_MIN = 5L
private val PERDA_MAXIMA: Duration = Duration.ofMinutes(10)

/**
 * A rota da [lista] mais parecida com as [feitas], e porquê; null com menos de 3 viagens, com uma só rota ou sem nada que a distinga.
 * Nunca uma que chegue mais de 10 min depois da primeira (para chegar a uma hora, que saia mais de 10 min antes da última).
 */
fun melhorParaTi(lista: List<Itinerario>, feitas: List<ViagemFeita>, chegarAs: Boolean): Pair<Itinerario, Razao>? {
    if (feitas.size < MIN_VIAGENS || lista.size < 2) return null
    val boas = if (chegarAs) lista.maxOf { it.partida }.let { u -> lista.filter { it.partida >= u - PERDA_MAXIMA } }
    else lista.minOf { it.chegada }.let { p -> lista.filter { it.chegada <= p + PERDA_MAXIMA } }

    val vezes = feitas.flatMap { it.linhas.distinct() }.groupingBy { it }.eachCount()
    // A linha que conta é a mais usada que nem todas as rotas têm: o Metro, comum a todas, não explica nada.
    val linhas = lista.map { r -> r.emVeiculo.mapNotNull { it.linhaNome }.toSet() }
    boas.mapNotNull { r ->
        r.emVeiculo.mapNotNull { it.linhaNome }.filter { l -> linhas.any { l !in it } }.maxByOrNull { vezes[it] ?: 0 }
            ?.let { l -> r to Razao.Linha(l, vezes[l] ?: 0) }
    }.maxByOrNull { it.second.vezes }?.takeIf { it.second.vezes >= MIN_NA_LINHA }?.let { return it }

    val diretas = boas.filter { it.transbordos == 0 && it.emVeiculo.isNotEmpty() }
    if (feitas.count { it.transbordos == 0 } * 3 >= feitas.size * 2 && diretas.isNotEmpty() && lista.any { it.transbordos > 0 }) {
        return diretas.first() to Razao.SemTransbordos
    }
    val menosAPe = boas.minBy { it.tempoAPe }
    if (feitas.map { it.aPeMin }.sorted()[feitas.size / 2] <= POUCO_A_PE_MIN && lista.all { it === menosAPe || it.tempoAPe >= menosAPe.tempoAPe.plusMinutes(DIFERENCA_A_PE_MIN) }) {
        return menosAPe to Razao.PoucoAPe
    }
    return null
}
