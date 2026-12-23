"""Casos de teste do ArgusServer pela API. Rode com o servidor no ar: python testes_api.py
Usa apenas dados com prefixo TESTE_. Não chama "encerrar todas" (derrubaria uma prova real).
Cada caso descreve o comportamento ESPERADO; FALHOU indica um ponto a melhorar."""
import json, sys, time, urllib.request, urllib.error
from concurrent.futures import ThreadPoolExecutor
from urllib.parse import quote

BASE = sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8080"
RUN = str(int(time.time()))[-5:]

def req(method, path, body=None, raw=None):
    data = raw if raw is not None else (json.dumps(body).encode() if body is not None else None)
    r = urllib.request.Request(BASE + path, data=data, method=method, headers={"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(r, timeout=20) as resp:
            return resp.status, resp.read().decode()
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode()

def start(student, exam):
    code, text = req("POST", "/api/session/start", {"student": student, "exam": exam})
    return code, (json.loads(text).get("session") if code == 200 else None)

def snapshot():
    return json.loads(req("GET", "/api/dashboard/snapshot")[1])

def card(session):
    return next((c for c in snapshot() if c["session"] == session), None)

def event(student, exam, session, action, type_="keyboard"):
    return req("POST", "/api/event", {"type": type_, "action": action, "student": student,
                                      "exam": exam, "session": session, "timestamp": int(time.time() * 1000)})

results = []
def check(name, ok, detail=""):
    results.append(bool(ok))
    print(f"{'PASSOU' if ok else 'FALHOU'} | {name}" + (f" | {detail}" if detail else ""))

P1, P2, P3 = f"TESTE_P1_{RUN}", f"TESTE_P2_{RUN}", f"TESTE_P3_{RUN}"
ana, bia, caio = f"TESTE_Ana_{RUN}", f"TESTE_Bia_{RUN}", f"TESTE_Caio_{RUN}"

# básico
code, s_ana = start(ana, P1)
check("login válido cria sessão", code == 200 and s_ana)
check("login repetido reaproveita a sessão (plugin reaberto)", start(ana, P1)[1] == s_ana)
check("nome com aspas é recusado", start('TESTE_"x', P1)[0] == 400)
check("nome vazio é recusado", start("   ", P1)[0] == 400)
check("JSON quebrado é recusado", req("POST", "/api/event", raw=b"{nada")[0] == 400)
event(ana, P1, s_ana, "CTRL_V")
check("evento aparece no dashboard", any(e["action"] == "CTRL_V" for e in card(s_ana)["events"]))

# eventos que não deveriam ser aceitos
check("evento de aluno inexistente é recusado", event("TESTE_Ninguem", P1, "x", "CTRL_C")[0] >= 400,
      "resposta " + str(event("TESTE_Ninguem", P1, "x", "CTRL_C")[0]))
_, s_bia = start(bia, P1)
event(ana, P1, s_bia, "FORJADO")
check("evento com a sessão de outro aluno é recusado",
      not any(e["action"] == "FORJADO" for e in card(s_bia)["events"]))
long_action = "X" * 400
code, _ = event(ana, P1, s_ana, long_action)
check("texto grande demais não se perde em silêncio",
      code >= 400 or any(e["action"] == long_action for e in card(s_ana)["events"]), f"resposta {code}")

# mesmo nome em mais de um lugar
_, outra = start(ana, P2)
check("entrar em outra prova encerra a sessão antiga", card(s_ana) is None and card(outra) is not None)
code, _ = req("GET", "/api/session/active/" + quote(ana))
check("aluno em duas provas: câmera ainda acha a sessão", code == 200, f"resposta {code}")
code, _ = req("POST", "/api/command/shutdown/" + quote(ana))
check("aluno em duas provas: professor consegue encerrar", code == 200, f"resposta {code}")

# encerramento individual
_, s_caio = start(caio, P1)
req("POST", "/api/command/shutdown/" + quote(caio))
check("encerrado sai do dashboard", card(s_caio) is None)
_, volta = start(caio, P1)
check("aluno encerrado pelo professor não consegue entrar de novo", volta is None,
      "ganhou sessão nova" if volta else "")
check("login bloqueado responde 403", start(caio, P1)[0] == 403)
check("aviso de encerramento do plugin ainda é aceito", event(caio, P1, s_caio, "PLUGIN_SHUTDOWN", "state")[0] == 200)
blocked = json.loads(req("GET", "/api/command/blocked")[1])
check("bloqueado aparece para o professor", any(b["student"] == caio for b in blocked))
code, _ = req("POST", f"/api/command/release/{quote(caio)}/{quote(P1)}")
check("professor libera o retorno", code == 200 and start(caio, P1)[0] == 200)
code, _ = event(caio, P1, s_caio, "DEPOIS_DO_FIM")
check("evento de sessão encerrada é recusado", code >= 400, f"resposta {code}")
code, _ = req("POST", "/api/command/shutdown/TESTE_NaoExiste")
check("encerrar aluno inexistente avisa o erro", code >= 400, f"resposta {code}")

# alertas continuam no cartão depois de muitos eventos
_, s_dudu = start(f"TESTE_Dudu_{RUN}", P1)
event(f"TESTE_Dudu_{RUN}", P1, s_dudu, "FERRAMENTA ABERTA: Teste", "plugin_suspect")
for i in range(25):
    event(f"TESTE_Dudu_{RUN}", P1, s_dudu, f"E{i}")
check("alerta não se perde depois de 25 eventos",
      any(a["action"] == "FERRAMENTA ABERTA: Teste" for a in card(s_dudu).get("alerts", [])))

# prova
code, _ = req("POST", "/api/session/exam/close/" + P1)
check("encerrar prova definitivamente", code == 200)
check("prova encerrada recusa novo aluno", start("TESTE_Novo", P1)[0] == 409)
check("prova encerrada não reinicia", req("POST", "/api/session/exam/start/" + P1)[0] == 409)
code, _ = req("POST", "/api/session/exam/close/TESTE_CODIGO_ERRADO_" + RUN)
check("código de prova digitado errado é avisado", code >= 400, f"resposta {code}")

# vários cliques / vários alunos ao mesmo tempo
with ThreadPoolExecutor(8) as pool:
    same = list(pool.map(lambda _: start(f"TESTE_Duplo_{RUN}", P2), range(8)))
ids = {s for _, s in same if s}
check("8 logins simultâneos do mesmo aluno geram 1 sessão", len(ids) == 1 and all(c == 200 for c, _ in same),
      f"sessões={len(ids)} respostas={sorted({c for c, _ in same})}")
with ThreadPoolExecutor(30) as pool:
    room = list(pool.map(lambda i: start(f"TESTE_Sala{i}_{RUN}", P3), range(30)))
check("30 alunos entrando juntos numa prova nova", all(c == 200 for c, _ in room),
      f"falharam={sum(c != 200 for c, _ in room)}")

print(f"\n{sum(results)} passaram, {len(results) - sum(results)} falharam")
