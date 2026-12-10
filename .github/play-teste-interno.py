"""Envia um AAB para o teste interno da Google Play e lança-o.

Uso: TOKEN=<acesso da Google> python3 play-teste-interno.py app.aab novidades.txt
"""
import json
import os
import sys
import urllib.error
import urllib.request

GOOGLE = "https://androidpublisher.googleapis.com"
EDICOES = "/androidpublisher/v3/applications/pt.pixellusitano.paragemcerta/edits"


def pedir(metodo, caminho, corpo=b"", tipo="application/json"):
    pedido = urllib.request.Request(GOOGLE + caminho, corpo, method=metodo, headers={
        "Authorization": "Bearer " + os.environ["TOKEN"], "Content-Type": tipo})
    with urllib.request.urlopen(pedido, timeout=300) as resposta:
        return json.load(resposta)


def enviar(aab, novidades):
    # Nada muda na Play antes do commit. Uma edição que fique a meio perde-se quando a corrida seguinte abre outra.
    edicao = EDICOES + "/" + pedir("POST", EDICOES, b"{}")["id"]
    codigo = pedir("POST", "/upload" + edicao + "/bundles?uploadType=media", aab, "application/octet-stream")["versionCode"]
    pedir("PUT", edicao + "/tracks/internal", json.dumps({"track": "internal", "releases": [{
        "versionCodes": [str(codigo)],
        "status": "completed",
        "releaseNotes": [{"language": "pt-PT", "text": novidades}],
    }]}).encode())
    # Sem este parâmetro, a Google cancela uma revisão que esteja a decorrer e recomeça-a com tudo o que houver por enviar.
    pedir("POST", edicao + ":commit?changesInReviewBehavior=ERROR_IF_IN_REVIEW")
    return codigo


if __name__ == "__main__":
    with open(sys.argv[1], "rb") as f:
        aab = f.read()
    with open(sys.argv[2], encoding="utf-8") as f:
        novidades = f.read().strip()
    try:
        print("No teste interno: versionCode", enviar(aab, novidades))
    except urllib.error.HTTPError as erro:
        print(erro.read().decode(errors="replace"))
        sys.exit(f"::error::A Google recusou {erro.url.split('/applications/')[-1]} com {erro.code}; a resposta está acima")
