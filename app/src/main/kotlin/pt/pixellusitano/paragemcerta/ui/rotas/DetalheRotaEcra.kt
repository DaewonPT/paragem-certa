package pt.pixellusitano.paragemcerta.ui.rotas

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import pt.pixellusitano.paragemcerta.core.rotas.emVeiculo
import pt.pixellusitano.paragemcerta.core.rotas.mesmaPartida
import pt.pixellusitano.paragemcerta.ui.comum.bordaDoFiltro
import pt.pixellusitano.paragemcerta.ui.tema.Icones
import androidx.compose.material3.Icon
import pt.pixellusitano.paragemcerta.ui.comum.SeloModo
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import pt.pixellusitano.paragemcerta.ui.comum.BotaoPrincipal
import pt.pixellusitano.paragemcerta.ui.comum.BotaoSecundario
import pt.pixellusitano.paragemcerta.ui.comum.CartaoAzulejo
import pt.pixellusitano.paragemcerta.ui.comum.RotuloAtraso
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import org.maplibre.android.geometry.LatLng
import pt.pixellusitano.paragemcerta.R
import pt.pixellusitano.paragemcerta.core.aovivo.troco
import pt.pixellusitano.paragemcerta.core.atraso.estado
import pt.pixellusitano.paragemcerta.core.modelo.Chegada
import pt.pixellusitano.paragemcerta.core.modelo.Etapa
import pt.pixellusitano.paragemcerta.core.modelo.Fonte
import pt.pixellusitano.paragemcerta.core.modelo.Itinerario
import pt.pixellusitano.paragemcerta.core.modelo.RefParagem
import pt.pixellusitano.paragemcerta.core.modelo.Veiculo
import pt.pixellusitano.paragemcerta.core.rede.Resultado
import pt.pixellusitano.paragemcerta.core.rotas.embarqueCm
import pt.pixellusitano.paragemcerta.core.viagem.rotaPassou
import pt.pixellusitano.paragemcerta.dados.Preferencias
import pt.pixellusitano.paragemcerta.dados.Repositorio
import pt.pixellusitano.paragemcerta.viagem.CM_INTERVALO
import pt.pixellusitano.paragemcerta.viagem.VEICULOS_INTERVALO
import pt.pixellusitano.paragemcerta.ui.comum.LISBOA_FUSO
import pt.pixellusitano.paragemcerta.ui.comum.LocalLimites
import pt.pixellusitano.paragemcerta.ui.comum.SeloLinha
import pt.pixellusitano.paragemcerta.ui.comum.contornoDeCima
import pt.pixellusitano.paragemcerta.ui.comum.corDaLinha
import pt.pixellusitano.paragemcerta.ui.comum.ladoDoIcone
import pt.pixellusitano.paragemcerta.ui.inicio.temLocalizacao
import pt.pixellusitano.paragemcerta.ui.mapa.Mapa
import pt.pixellusitano.paragemcerta.ui.mapa.Percurso
import pt.pixellusitano.paragemcerta.ui.tema.CoresAtraso
import pt.pixellusitano.paragemcerta.ui.tema.LocalEscuro
import pt.pixellusitano.paragemcerta.ui.viagem.PreparacaoViagem
import java.time.Duration
import java.time.Instant

/** Sem desenho da fonte, o troço vai em linha reta de uma ponta à outra. */
private fun Etapa.pontos() = desenho.ifEmpty { listOf(de.lat to de.lon, para.lat to para.lon) }

/** "1103", "Vd + Vm": as linhas da rota, por ordem. */
private fun Itinerario.linhas() = emVeiculo.mapNotNull { it.linhaNome }.joinToString(" + ")

internal fun hex(c: Color) = "#%06X".format(c.toArgb() and 0xFFFFFF)

/** O percurso de cada etapa no mapa, com a cor da linha. Com [atual] (a etapa da viagem), as outras vão esbatidas. */
internal fun Itinerario.percursos(atual: Int? = null) =
    etapas.mapIndexed { i, e -> Percurso(e.pontos(), hex(corDaLinha(e.cor, e.modo)), e.aPe, esbatido = atual != null && i != atual) }

/** O Transitous chama START e END às pontas dadas em coordenadas; nunca são o nome de uma paragem. */
private val NOMES_DE_COORDENADA = setOf("START", "END")

/**
 * O itinerário com os nomes que a pessoa viu na origem e no destino, onde a fonte pôs START ou END. Um nome verdadeiro
 * (a paragem escolhida) fica: são estes nomes que a viagem diz na notificação, no "Chegaste a ..." e na partilha.
 */
fun Itinerario.comNomes(de: String, para: String): Itinerario = copy(
    etapas = etapas.mapIndexed { i, e ->
        e.copy(
            de = if (i == 0 && e.de.nome in NOMES_DE_COORDENADA) e.de.copy(nome = de) else e.de,
            para = if (i == etapas.lastIndex && e.para.nome in NOMES_DE_COORDENADA) e.para.copy(nome = para) else e.para,
        )
    },
)

/**
 * [seguida]: a etapa cujo autocarro se mostra no mapa, só uma de cada vez (null = nenhuma); [aoSeguir] escolhe outra.
 * [comunidadeLigada]: o interruptor `comunidade` da config, para a viagem saber se pode pedir os relatos ao servidor.
 * [partidas]: as rotas do mesmo cartão ainda por partir; tocar noutra ([aoEscolherPartida]) troca a rota aberta.
 */
@Composable
fun DetalheRotaEcra(
    it: Itinerario, de: String, para: String, repositorio: Repositorio, preferencias: Preferencias, aoComecou: () -> Unit, aoVoltar: () -> Unit,
    seguida: Int?, aoSeguir: (Int) -> Unit,
    preparar: Boolean, aoPreparar: (Boolean) -> Unit,
    comunidadeLigada: Boolean = false,
    partidas: List<Itinerario> = emptyList(), aoEscolherPartida: (Itinerario) -> Unit = {},
) {
    val contexto = LocalContext.current
    val escuro = LocalEscuro.current
    val etapaSeguida = seguida?.let(it.etapas::getOrNull)
    val (autocarro, estadoAutocarro, trajeto) = rememberAutocarro(repositorio, seguida, etapaSeguida)
    var centrar by remember { mutableIntStateOf(0) }
    var centrado by remember(seguida) { mutableStateOf(false) }
    LaunchedEffect(seguida, autocarro != null) {
        if (autocarro != null && !centrado) {
            centrado = true
            centrar++
        }
    }
    DetalheRotaConteudo(
        it, de, para,
        mapa = {
            val percursos = it.percursos()
            val inicio = percursos.first().pontos.first()
            Mapa(
                paragens = emptyList(), enquadrar = emptyList(), veiculos = listOfNotNull(autocarro),
                coresLinhas = if (autocarro == null || etapaSeguida == null) emptyMap()
                else mapOf(autocarro.linhaId to hex(corDaLinha(etapaSeguida.cor, etapaSeguida.modo))),
                escuro = escuro, centroInicial = LatLng(inicio.first, inicio.second), camaraInicial = null, centrarEm = null,
                aoMoverCamara = { _, _, _, _, _ -> }, aoTocarParagem = {}, aoTocarVeiculo = {},
                modifier = Modifier.fillMaxSize(), percursos = percursos, mostrarPosicao = temLocalizacao(contexto),
                centrarNoVeiculo = centrar,
                trajeto = etapaSeguida?.takeIf { trajeto.size >= 2 }?.let { Percurso(trajeto, hex(corDaLinha(it.cor, it.modo)), aPe = false) },
                paragemDoVeiculo = etapaSeguida?.de?.let { it.lat to it.lon },
            )
        },
        partidas = partidas,
        aoEscolherPartida = aoEscolherPartida,
        seguida = seguida,
        estadoAutocarro = estadoAutocarro,
        aoVerAutocarro = { i -> if (seguida == i) centrar++ else aoSeguir(i) },
        aoVoltar = aoVoltar,
        // Uma rota que já passou abria o ecrã da viagem e fechava-o logo, sem dizer nada.
        // Limite: só se vê ao tocar; uma rota que passe durante a preparação, ou que comece num veículo com menos de ~2 h de atraso, ainda arranca.
        aoComecar = {
            if (rotaPassou(it, Instant.now())) Toast.makeText(contexto, R.string.detalhe_rota_passou, Toast.LENGTH_LONG).show()
            else aoPreparar(true)
        },
        aoPartilhar = {
            val envio = Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, textoPartilha(it, de, para, LISBOA_FUSO))
            contexto.startActivity(Intent.createChooser(envio, null))
        },
        aoAbrirTvde = {
            // Sem a app da loja (telemóveis sem Google), abre a loja no navegador.
            runCatching { contexto.startActivity(intentTvde(contexto.packageManager)) }.onFailure {
                runCatching {
                    contexto.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/search?q=TVDE&c=apps")))
                }
            }
        },
    )
    if (preparar) {
        PreparacaoViagem(
            remember(it, de, para) { it.comNomes(de, para) }, preferencias,
            aoComecou = {
                aoPreparar(false)
                aoComecou()
            },
            aoCancelar = { aoPreparar(false) },
            comunidadeLigada = comunidadeLigada,
        )
    }
}

/**
 * O autocarro da [etapa] seguida ([i]), o que dizer dele e o caminho dele até à paragem de embarque (vazio depois de lá passar ou
 * sem a forma do percurso). Com o ecrã visível pede as chegadas da paragem de embarque com a situação ao vivo a cada 30 s (assim
 * também se acha o autocarro de uma chegada sem estimativa) e recolhe os veículos da CM (15 s); sem etapa, ou fora do ecrã, não
 * pede nada. Numa falha nada muda: fica o último autocarro conhecido. Depois de o ver no mapa segue a viagem dele, mesmo quando
 * passa na paragem e sai das chegadas.
 */
@Composable
internal fun rememberAutocarro(repositorio: Repositorio, i: Int?, etapa: Etapa?): Triple<Veiculo?, EstadoAutocarro, List<Pair<Double, Double>>> {
    val paragem = etapa?.embarqueCm()
    val ciclo = LocalLifecycleOwner.current.lifecycle
    var chegadas by remember(i) { mutableStateOf(emptyList<Chegada>()) }
    var voltas by remember(i) { mutableIntStateOf(0) }
    LaunchedEffect(i) {
        if (paragem == null) return@LaunchedEffect
        ciclo.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                (repositorio.chegadasComSituacao(RefParagem(Fonte.CM, paragem)) as? Resultado.Ok)?.let { chegadas = it.valor }
                voltas++
                delay(CM_INTERVALO.toMillis())
            }
        }
    }
    val veiculos by remember(paragem != null) { if (paragem != null) repositorio.veiculos() else emptyFlow() }
        .collectAsStateWithLifecycle<List<Veiculo>?>(null) // null = ainda sem resposta
    var guardada by remember(i) { mutableStateOf<String?>(null) }
    val autocarro = remember(etapa, chegadas, veiculos) {
        etapa?.let { autocarroDaEtapa(chegadas, veiculos.orEmpty(), it, Instant.now(), guardada) }
    }
    LaunchedEffect(autocarro?.viagem) { autocarro?.viagem?.let { guardada = it } }
    // Só com o autocarro ainda antes da paragem; as leituras em que ele não se mexe não pedem nem cortam outra vez.
    val emFalta = autocarro?.let { a -> chegadas.firstOrNull { it.idViagem == a.viagem }?.paragensEmFalta }
    // A forma pede-se só pelo percurso: com a rede lenta, cada leitura dos veículos (15 s) recomeçava o pedido e o caminho nunca
    // aparecia; uma leitura das chegadas cortada pelo prazo (emFalta nulo) também o cortava.
    val padrao = autocarro?.padrao
    val forma by produceState<List<Pair<Double, Double>>?>(null, padrao) {
        value = null // a de outro percurso não serve para este autocarro
        // Uma falha tenta-se outra vez a cada leitura dos veículos, até a forma chegar ou o percurso mudar (que cancela isto).
        while (padrao != null && value == null) {
            ciclo.currentStateFlow.first { it.isAtLeast(Lifecycle.State.STARTED) } // fora do ecrã não pede
            value = repositorio.formaDoPadrao(padrao)
            if (value == null) delay(VEICULOS_INTERVALO.toMillis())
        }
    }
    val trajeto = remember(forma, autocarro?.id, autocarro?.lat, autocarro?.lon, emFalta, etapa) {
        val a = autocarro
        if (a == null || etapa == null || emFalta == null) emptyList()
        else forma?.let { troco(it, a.lat to a.lon, etapa.de.lat to etapa.de.lon) }.orEmpty()
    }
    return Triple(autocarro, estadoAutocarro(autocarro, voltas, veiculos != null), trajeto)
}

@Composable
fun DetalheRotaConteudo(
    it: Itinerario,
    de: String,
    para: String,
    mapa: @Composable () -> Unit,
    aoVoltar: () -> Unit,
    aoComecar: () -> Unit,
    aoPartilhar: () -> Unit,
    aoAbrirTvde: () -> Unit,
    modifier: Modifier = Modifier,
    /** A etapa cujo autocarro se procura (null = nenhuma) e o que já se sabe dele; o toque em "Onde está o autocarro?" dá o índice da etapa. */
    seguida: Int? = null,
    estadoAutocarro: EstadoAutocarro = EstadoAutocarro.A_PROCURAR,
    aoVerAutocarro: (Int) -> Unit = {},
    partidas: List<Itinerario> = emptyList(),
    aoEscolherPartida: (Itinerario) -> Unit = {},
) {
    val cores = MaterialTheme.colorScheme
    Box(modifier.fillMaxSize().background(cores.background)) {
        Box(Modifier.fillMaxWidth().height(ALTURA_DO_MAPA)) {
            mapa()
            Surface(
                shape = CircleShape, shadowElevation = 4.dp, border = BorderStroke(1.dp, cores.outlineVariant),
                modifier = Modifier.statusBarsPadding().padding(8.dp),
            ) {
                IconButton(onClick = aoVoltar, Modifier.size(48.dp)) { Icon(Icones.Voltar, stringResource(R.string.voltar)) }
            }
        }
        // A folha com os dados sobe 28 dp por cima do mapa, de topo redondo e com contorno.
        val forma = MaterialTheme.shapes.extraLarge.copy(bottomStart = CornerSize(0.dp), bottomEnd = CornerSize(0.dp))
        LazyColumn(
            Modifier.fillMaxSize().padding(top = ALTURA_DO_MAPA - 28.dp)
                .clip(forma)
                .background(cores.background)
                .contornoDeCima(cores.outlineVariant, forma),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "$de → $para", Modifier.semantics { heading() },
                        color = cores.onSurface, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Black,
                    )
                    Text(
                        "${textoDuracao(it.duracao)} · ${it.partida.horaLisboa()} – ${it.chegada.horaLisboa()}",
                        color = cores.onSurfaceVariant,
                    )
                }
            }
            if (partidas.any { r -> !r.mesmaPartida(it) }) item {
                val variasLinhas = partidas.distinctBy { r -> r.linhas() }.size > 1
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.detalhe_outras_partidas), color = cores.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
                    // Abre na partida escolhida: para chegar a uma hora é a última, e ficava fora do ecrã.
                    val fila = rememberLazyListState(partidas.indexOfFirst { r -> r.mesmaPartida(it) }.coerceAtLeast(0))
                    LazyRow(state = fila, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(partidas) { r ->
                            val escolhida = r.mesmaPartida(it)
                            val hora = r.emVeiculo.first().partida.horaLisboa()
                            FilterChip(
                                selected = escolhida, onClick = { if (!escolhida) aoEscolherPartida(r) }, border = bordaDoFiltro(escolhida),
                                label = { Text(if (variasLinhas) "$hora · ${r.linhas()}" else hora) },
                            )
                        }
                    }
                }
            }
            item {
                CartaoAzulejo(Modifier.fillMaxWidth()) {
                    it.etapas.forEachIndexed { i, e ->
                        val daCm = e.embarqueCm() != null
                        LinhaEtapa(
                            e, paraNome = if (i == it.etapas.lastIndex) para else e.para.nome,
                            aoVerAutocarro = { aoVerAutocarro(i) }.takeIf { daCm },
                            estadoAutocarro = estadoAutocarro.takeIf { daCm && i == seguida },
                        )
                        HorizontalDivider(color = cores.outlineVariant)
                    }
                    Hora(it.chegada.horaLisboa(), cores.onSurface) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icones.Lugar, null, Modifier.size(ladoDoIcone(20)), tint = cores.primary)
                            Text(stringResource(R.string.detalhe_chegada, para), color = cores.onSurface, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
            item {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    BotaoPrincipal(aoComecar, Modifier.fillMaxWidth()) { Text(stringResource(R.string.detalhe_comecar)) }
                    BotaoSecundario(aoPartilhar, Modifier.fillMaxWidth()) { Text(stringResource(R.string.detalhe_partilhar)) }
                    BotaoSecundario(aoAbrirTvde, Modifier.fillMaxWidth()) { Text(stringResource(R.string.detalhe_tvde)) }
                }
            }
        }
    }
}

private val ALTURA_DO_MAPA = 260.dp

/** Hora à esquerda, numa coluna fixa, e o que acontece a essa hora à direita. */
@Composable
private fun Hora(hora: String, cor: Color, conteudo: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        // Largura mínima, não fixa: com letra grande a hora cresce em vez de partir em duas linhas.
        Text(hora, Modifier.widthIn(min = 56.dp), color = cor, fontWeight = FontWeight.ExtraBold, softWrap = false)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) { conteudo() }
    }
}

/** [aoVerAutocarro]: só nas etapas da CM, com o botão "Onde está o autocarro?"; [estadoAutocarro]: só na etapa seguida. */
@Composable
private fun LinhaEtapa(e: Etapa, paraNome: String, aoVerAutocarro: (() -> Unit)?, estadoAutocarro: EstadoAutocarro?) {
    val cores = MaterialTheme.colorScheme
    val minutos = minutosDe(Duration.between(e.partida, e.chegada)).toInt()
    if (e.aPe) {
        Hora(e.partida.horaLisboa(), cores.onSurfaceVariant) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icones.APe, null, Modifier.size(ladoDoIcone(20)), tint = cores.onSurfaceVariant)
                Text(
                    stringResource(R.string.detalhe_a_pe, minutos) + (e.distancia?.let { " (${textoDistancia(it)})" } ?: ""),
                    color = cores.onSurface,
                )
            }
            Text(stringResource(R.string.detalhe_ate, paraNome), color = cores.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
    } else {
        val prevista = e.partida.takeIf { e.aoVivo }
        val limites = LocalLimites.current
        val corHora = CoresAtraso.cor(estado(e.partidaProgramada, prevista, limites), LocalEscuro.current)
        val paragens = e.paragensIntermedias + 1 // contando a paragem onde se sai
        Hora(e.partida.horaLisboa(), corHora) {
            val selo = @Composable { e.linhaNome?.let { SeloLinha(it, corDaLinha(e.cor, e.modo)) } ?: SeloModo(e.modo, corDaLinha(e.cor, e.modo)) }
            val nome = @Composable {
                Text(
                    listOfNotNull(nomeModo(e.modo), e.linhaNome).joinToString(" ") + (e.destino?.let { " → $it" } ?: ""),
                    color = cores.onSurface, fontWeight = FontWeight.Bold,
                )
            }
            // Com letra grande o selo vai para cima do nome: ao lado, a palavra "Autocarro" partia a meio.
            if (LocalDensity.current.fontScale >= 1.5f) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { selo(); nome() }
            else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { selo(); nome() }
            RotuloAtraso(e.partidaProgramada, prevista, limites, corHora)
            Text(
                listOf(
                    textoDuracao(Duration.between(e.partida, e.chegada)),
                    pluralStringResource(R.plurals.detalhe_paragens, paragens, paragens),
                    stringResource(R.string.detalhe_sai_em, paraNome),
                ).joinToString(" · "),
                color = cores.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
            )
            aoVerAutocarro?.let { ver ->
                val acao = stringResource(R.string.detalhe_ver_autocarro, e.linhaNome.orEmpty())
                // Com duas etapas da CM há dois botões iguais: a ação diz a linha a quem salta de controlo em controlo.
                BotaoSecundario(ver, Modifier.semantics { onClick(label = acao) { ver(); true } }) {
                    // Com letra grande o ícone sai: ao lado dele, o "autocarro?" partia a meio.
                    if (LocalDensity.current.fontScale < 1.5f) Icon(Icones.Lugar, null, Modifier.padding(end = 8.dp).size(ladoDoIcone(18)))
                    Text(stringResource(R.string.detalhe_onde_esta_autocarro))
                }
            }
            estadoAutocarro?.let {
                Text(
                    stringResource(
                        when (it) {
                            EstadoAutocarro.A_PROCURAR -> R.string.detalhe_autocarro_a_procurar
                            EstadoAutocarro.SEM_POSICAO -> R.string.detalhe_autocarro_sem_posicao
                            EstadoAutocarro.NO_MAPA -> R.string.detalhe_autocarro_no_mapa
                        },
                    ),
                    // Educado: o leitor de ecrã diz cada mudança sem cortar o que estiver a ler.
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = cores.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}
