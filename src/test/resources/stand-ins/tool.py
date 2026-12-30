#!/usr/bin/env python3
"""Stands in for an AI command-line tool, so no test needs an account.

The file name it is run as decides which tool it copies. STAND_IN decides how it behaves:
good (default), invented, broken, broken-once, signed-out, fails, slow.
It writes what it was given to the folder in STAND_IN_LOG.
"""
import json, os, re, sys, time

name = os.path.basename(sys.argv[0])
args = sys.argv[1:]
mode = os.environ.get("STAND_IN", "good")
log = os.environ["STAND_IN_LOG"]

if args == ["--version"]:
    print("1.0"); sys.exit(0)
if args in (["auth", "status"], ["login", "status"]):
    print("{}"); sys.exit(1 if mode == "signed-out" else 0)

prompt = sys.stdin.read()
runs = len([f for f in os.listdir(log) if f.startswith("run")])
with open(f"{log}/run{runs}.json", "w") as f:
    json.dump({"args": args, "prompt": prompt, "folder": os.getcwd(), "files": os.listdir("."), "pid": os.getpid()}, f)

# Copilot ignores piped text when -p is given too.
if name == "copilot" and ("-p" in args or "--prompt" in args): prompt = ""

def finish(text, error=False):
    if name == "claude":
        reply = {"type": "result", "subtype": "success", "is_error": error, "result": text}
        if not error:
            try: reply["structured_output"] = json.loads(text)
            except ValueError: pass
        print(json.dumps(reply))
    elif error and name == "codex":  # It repeats the whole prompt first.
        print(f"OpenAI Codex v0\n--------\nuser\n{prompt}\nwarning: something else\nERROR: {text}\nERROR: {text}", file=sys.stderr)
    elif error: print(text, file=sys.stderr)
    elif name == "copilot": print("Here it is:\n```json\n" + text + "\n```")
    else: print(text)
    sys.exit(1 if error else 0)

if mode == "slow": time.sleep(60)
if mode in ("fails", "signed-out"): finish("The service is not available", error=True)
if mode == "broken" or (mode == "broken-once" and runs == 0): finish("Sorry, I cannot do that.")
ids = re.findall(r"^### (?:Method|Connection|Flow): (.+)$", prompt, re.M)
answers = [{"id": i, "summary": f"Explains {i}.", "warning": None} for i in ids]
if mode == "invented": answers.append({"id": "shop.Made#up()", "summary": "Not real.", "warning": None})
if re.search(r"^### Change to summarise$", prompt, re.M):
    ids = re.findall(r"^id: (.+)$", prompt, re.M)
    items = [{"text": "Does it.", "ids": ids}] + ([{"text": "Not real.", "ids": ["shop.Made#up()"]}] if mode == "invented" else [])
    finish(json.dumps({"overview": f"Changes {len(ids)} things.", "items": items}))
if re.search(r"^### Task$", prompt, re.M):
    task = prompt.split("\n### Task\n")[1].split("\n")[0]
    ids = re.findall(r"^id: (.+)$", prompt, re.M) + (["shop.Made#up()"] if mode == "invented" else [])
    finish(json.dumps({"askedNotFound": [{"quote": task, "question": "Is this done?"}], "foundNotAsked": [{"id": i, "question": f"Why {i}?"} for i in ids]}))
finish(json.dumps({"explanations": answers}))
