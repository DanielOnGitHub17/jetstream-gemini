#!/usr/bin/env python3
"""Scores models at sorting mid-task speech, on the labelled set in triage_set.json.

  python scripts/triage_eval.py --model claude-haiku-5-5
  python scripts/triage_eval.py --model gpt-6-luna
  python scripts/triage_eval.py --model typesafe/jev-1.13

The prompt and the rules that need no model are read from the app's own Triage.kt, so this
measures what ships. Keys come from the environment or the repository's .env file
(ANTHROPIC_API_KEY, OPENAI_API_KEY, OPENROUTER_KEY or OPENROUTER_API_KEY) and are never printed.
"""
import argparse, json, os, re, statistics, sys, time, urllib.error, urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
KOTLIN = os.path.join(ROOT, "agent-core/src/main/kotlin/dev/jetstream/core/agent")
LABELS = ["IGNORE", "STOP", "PAUSE", "RESUME", "QUESTION", "CORRECTION", "NEW_GOAL", "UNSURE"]
COMMANDS = {"STOP", "CORRECTION", "NEW_GOAL", "PAUSE", "RESUME", "QUESTION"}
JEV_FLOOR = 0.9
PRICES = {"claude-haiku-5-5": (0.10, 0.50), "gpt-6-luna": (0.10, 0.50), "gpt-6.1-terra": (1.0, 5.0), "typesafe/jev-1.13": (0.042, 0.0)}


def key(*names):
    env = {}
    try:
        for line in open(os.path.join(ROOT, ".env"), encoding="utf-8"):
            m = re.match(r"\s*([A-Z_]+)\s*=\s*(.*)$", line)
            if m and m.group(2).strip():
                env[m.group(1)] = m.group(2).strip().strip("\"'")
    except OSError:
        pass
    for name in names:
        value = os.environ.get(name) or env.get(name)
        if value:
            return value
    sys.exit("no key: set one of " + ", ".join(names))


def kotlin(name):
    return open(os.path.join(KOTLIN, name), encoding="utf-8").read()


def prompt():
    return re.search(r'const val PROMPT = """(.*?)"""', kotlin("Triage.kt"), re.S).group(1)


def local_rules():
    words = lambda text: set(re.findall(r'"([^"]+)"', text))
    spoken = kotlin("SpokenCommand.kt")
    commands = {label: words(re.search(label + r" to setOf\((.*?)\)", spoken, re.S).group(1)) for label in ("STOP", "PAUSE", "RESUME")}
    backchannel = words(re.search(r"BACKCHANNEL = setOf\((.*?)\)\n", kotlin("Triage.kt"), re.S).group(1))

    def local(said):
        plain = re.sub(r" +", " ", re.sub(r"[^a-z ]", "", said.lower())).strip()
        for prefix in ("okay ", "ok "):
            if plain.startswith(prefix):
                command = plain[len(prefix):]
                break
        else:
            command = plain
        command = command[:-7] if command.endswith(" please") else command
        for label, group in commands.items():
            if command in group:
                return label
        spaced = re.sub(r" +", " ", re.sub(r"[^a-z]", " ", said.lower())).strip()
        return "IGNORE" if not spaced or spaced in backchannel else None
    return local


def describe(task, said):
    lines = ["Task the user gave: " + task["request"]]
    if task["plan"]:
        lines.append("Plan:")
        lines += [f"- [{status}] {title}" for status, title in task["plan"]]
    if task["doing"]:
        lines.append("Doing right now: " + task["doing"])
    lines.append(f'Heard: "{said}"')
    return "\n".join(lines)


def post(url, headers, body):
    request = urllib.request.Request(url, json.dumps(body).encode(), {"Content-Type": "application/json", **headers})
    started = time.perf_counter()
    try:
        with urllib.request.urlopen(request, timeout=30) as reply:
            return json.load(reply), (time.perf_counter() - started) * 1000
    except urllib.error.HTTPError as e:
        sys.exit(f"HTTP {e.code} from {url.split('/')[2]}: {e.read().decode(errors='replace')[:300]}")


def anthropic(model, system, text):
    reply, ms = post("https://api.anthropic.com/v1/messages",
                     {"x-api-key": key("ANTHROPIC_API_KEY"), "anthropic-version": "2023-06-01"},
                     {"model": model, "max_tokens": 60, "system": system, "thinking": {"type": "disabled"},
                      "output_config": {"effort": "low"}, "messages": [{"role": "user", "content": text}]})
    usage = reply["usage"]
    tokens_in = usage["input_tokens"] + usage.get("cache_read_input_tokens", 0) + usage.get("cache_creation_input_tokens", 0)
    return "".join(b.get("text", "") for b in reply["content"]), ms, tokens_in, usage["output_tokens"]


def openai(model, system, text):
    reply, ms = post("https://api.openai.com/v1/responses", {"Authorization": "Bearer " + key("OPENAI_API_KEY", "OPENAI_KEY")},
                     {"model": model, "instructions": system, "input": text, "reasoning": {"effort": "none"},
                      "max_output_tokens": 60, "store": False})
    out = "".join(c.get("text", "") for item in reply["output"] if item["type"] == "message" for c in item["content"])
    return out, ms, reply["usage"]["input_tokens"], reply["usage"]["output_tokens"]


def jev(model, system, text):
    criteria = dict(re.findall(r"^([A-Z_]+): (.*)$", system, re.M))
    reply, ms = post("https://openrouter.ai/api/v1/decisions", {"Authorization": "Bearer " + key("OPENROUTER_KEY", "OPENROUTER_API_KEY")},
                     {"model": model, "state": text, "questions": {"kind": {
                         "type": "choice", "instructions": system.split("\n\n")[0], "criteria": criteria}}})
    answer = reply.get("answers", {}).get("kind", {})
    label = answer.get("choice") if answer.get("choice") in LABELS else "UNSURE"
    # Jev says how sure it is, so the fail-safe is applied here: an unsure IGNORE or interruption is passed on instead.
    if label in ("IGNORE", "CORRECTION", "STOP") and answer.get("probabilities", {}).get(label, 0) < JEV_FLOOR:
        label = "UNSURE"
    usage = reply.get("usage", {})
    return label, ms, usage.get("prompt_tokens", usage.get("input_tokens", 0)), 0


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--model", required=True)
    parser.add_argument("--show", action="store_true", help="list every miss")
    args = parser.parse_args()
    call = jev if "jev" in args.model else openai if args.model.startswith("gpt") else anthropic
    data = json.load(open(os.path.join(ROOT, "scripts/triage_set.json"), encoding="utf-8"))
    system, local = prompt(), local_rules()
    right = dropped = false_alarm = locally = tokens_in = tokens_out = 0
    times, misses = [], []
    for row in data["utterances"]:
        got = local(row["said"])
        if got:
            locally += 1
        else:
            reply, ms, t_in, t_out = call(args.model, system, describe(data["tasks"][row["task"]], row["said"]))
            words = re.sub(r"[^A-Z_]", "", (reply.strip().splitlines() or [""])[0].upper())
            got = words if words in LABELS else "UNSURE"
            times.append(ms)
            tokens_in += t_in
            tokens_out += t_out
        ok = got in row["expect"]
        right += ok
        # The two mistakes that hurt: a command thrown away, and work interrupted for nothing.
        if got == "IGNORE" and not ok and set(row["expect"]) <= COMMANDS | {"UNSURE"}:
            dropped += 1
        if got in ("CORRECTION", "STOP") and row["expect"] == ["IGNORE"]:
            false_alarm += 1
        if not ok:
            misses.append(f'  {got:<10} expected {"/".join(row["expect"]):<24} "{row["said"]}"')
    n = len(data["utterances"])
    price_in, price_out = PRICES.get(args.model, (0, 0))
    cost = (tokens_in * price_in + tokens_out * price_out) / 1_000_000
    times.sort()
    print(f"{args.model}: {right}/{n} right ({100 * right / n:.0f}%), {dropped} commands dropped, {false_alarm} false interruptions; "
          f"{locally} settled on the device, {len(times)} sent to the model: median {statistics.median(times):.0f} ms, "
          f"90th percentile {times[int(len(times) * 0.9) - 1]:.0f} ms, ${cost / max(len(times), 1) * 1000:.3f} per 1000 utterances")
    if args.show:
        print("\n".join(misses))


if __name__ == "__main__":
    main()
