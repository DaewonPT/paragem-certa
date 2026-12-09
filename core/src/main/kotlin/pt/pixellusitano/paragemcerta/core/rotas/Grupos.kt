package pt.pixellusitano.paragemcerta.core.rotas

import pt.pixellusitano.paragemcerta.core.modelo.Etapa
import pt.pixellusitano.paragemcerta.core.modelo.Itinerario

val Itinerario.emVeiculo: List<Etapa> get() = etapas.filter { !it.aPe }

// O Intercidades e o Alfa pedem bilhete próprio: quem conta com um urbano não os pode apanhar.
private val COM_BILHETE_PROPRIO = setOf("IC", "AP")

/** As paragens onde se entra e sai, etapa a etapa; null (sem veículo, ou sem o id de uma paragem) = não se junta a nenhuma outra. */
private fun Itinerario.paragensUsadas(): List<Any>? {
    if (emVeiculo.isEmpty()) return null
    return emVeiculo.map { e ->
        Triple(e.paragens.firstOrNull()?.id ?: return null, e.paragens.last().id ?: return null, e.linhaNome.takeIf { it in COM_BILHETE_PROPRIO })
    }
}

/** As rotas de cada cartão: as que entram e saem nas mesmas paragens, seja qual for a linha ou a hora, por ordem de partida e sem repetir. */
fun agrupar(lista: List<Itinerario>): List<List<Itinerario>> =
    lista.withIndex().groupBy({ (i, r) -> r.paragensUsadas() ?: i }, { it.value }).values.map { g ->
        g.sortedBy { it.partida }.distinctBy { r -> r.emVeiculo.map { it.linhaNome to it.partidaProgramada } }
    }

/** A rota que o cartão mostra: a que chega primeiro (e sai mais tarde) ou, para chegar a uma hora, a última a sair. */
fun List<Itinerario>.principal(chegarAs: Boolean): Itinerario =
    if (chegarAs) maxBy { it.partida } else minWith(compareBy<Itinerario> { it.chegada }.thenByDescending { it.partida })
