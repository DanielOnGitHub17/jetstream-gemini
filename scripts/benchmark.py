#!/usr/bin/env python3
"""Runs a fixed set of tasks on a connected device and prints where the time went.

Needs a debug build with the accessibility service on and an API key saved. Every task is typed
through the debug receiver from the home screen in a fresh conversation, so runs are comparable.
It changes dark theme and Do Not Disturb and puts both back the way it found them.

    python scripts/benchmark.py --serial emulator-5554 --label "baseline" [--tasks dark,search] [--repeat 2]
        [--model claude-haiku-5-5] [--effort low] [--fast true] [--long-edge 1024]

With --learned it measures learned shortcuts instead: each task runs twice, first with its shortcut
forgotten so that the model does it, then again so that the saved steps are repeated.

    python scripts/benchmark.py --serial <tablet> --label "learned" --instant false --warm --learned --tasks dnd_on,search

The model, effort, fast mode, screenshot size and shortcut setting stay set in the app afterwards.
Without --learned, learned shortcuts are switched off so that every run measures the model.
"""
import argparse
import os
import re
import subprocess
import sys
import time

RECEIVER = "dev.jetstream.app/.debug.SelfTestReceiver"
ACTION = "dev.jetstream.app.SELF_TEST"


def find_adb():
    sdk = os.environ.get("ANDROID_HOME") or os.path.join(os.environ.get("LOCALAPPDATA", ""), "Android", "Sdk")
    path = os.path.join(sdk, "platform-tools", "adb.exe" if os.name == "nt" else "adb")
    return path if os.path.exists(path) else "adb"


class Device:
    def __init__(self, serial):
        self.base = [find_adb()] + (["-s", serial] if serial else [])

    def adb(self, *args):
        return subprocess.run(self.base + list(args), capture_output=True, text=True, errors="replace").stdout

    def shell(self, command):
        return self.adb("shell", command).strip()

    def night(self):
        return "yes" in self.shell("cmd uimode night")

    def zen(self):
        return self.shell("settings get global zen_mode")

    def log(self):
        return self.adb("logcat", "-d", "-s", "JetStream")

    def elements(self):
        self.adb("logcat", "-c")
        self.shell(f"am broadcast -n {RECEIVER} -a {ACTION} --ez dump true")
        time.sleep(1.5)
        return self.log()


TASKS = {
    "dark": dict(
        say="turn on dark theme",
        before=lambda d: d.shell("cmd uimode night no"),
        check=lambda d: d.night(),
    ),
    "search": dict(
        say="open Settings and search for bluetooth",
        before=lambda d: None,
        check=lambda d: re.search(r'input "bluetooth"', d.elements(), re.I) is not None,
    ),
    "dnd": dict(
        say="turn on Do Not Disturb, then turn it off again",
        before=lambda d: d.shell("cmd notification set_dnd off"),
        check=lambda d: d.zen() == "0",
    ),
    "dnd_on": dict(
        say="turn on Do Not Disturb",
        before=lambda d: d.shell("cmd notification set_dnd off"),
        check=lambda d: d.zen() != "0",
    ),
    "timer": dict(
        say="open the Clock app and start a 10 second timer",
        before=lambda d: d.shell("am force-stop com.google.android.deskclock"),
        # The timer only posts its notification once the Clock app is out of sight.
        check=lambda d: (d.shell("input keyevent KEYCODE_HOME"), time.sleep(1.5))
        and "deskclock" in d.shell("dumpsys notification --noredact | grep 'pkg=com.google.android.deskclock'"),
        after=lambda d: (time.sleep(1), d.shell("am force-stop com.google.android.deskclock")),
    ),
}


DEFAULT_TASKS = "dark,search,dnd,timer"
# "dnd" ends as it began, so a repeat that did nothing would look right.
LEARNED_TASKS = "dark,search,dnd_on,timer"


def run(device, name, timeout, extras="", warm=False):
    task = TASKS[name]
    task["before"](device)
    device.shell("am force-stop com.android.settings")
    device.shell("am force-stop com.google.android.settings.intelligence")
    device.shell("input keyevent KEYCODE_HOME")
    time.sleep(2)
    if warm:
        # Stands in for the moment the microphone opens, a few seconds before the request is in.
        device.shell(f"am broadcast -n {RECEIVER} -a {ACTION} --ez warm true{extras}")
        time.sleep(3)
    device.adb("logcat", "-c")
    device.shell(f"am broadcast -n {RECEIVER} -a {ACTION} --es say '{task['say']}' --ez fresh true{extras}")
    deadline = time.time() + timeout
    log = ""
    while time.time() < deadline:
        time.sleep(2)
        log = device.log()
        if "task ended" in log or "task failed" in log:
            break
    time.sleep(1.5)
    log = device.log()
    result = dict(task=name, outcome="timeout", ok=False, steps=[])
    ended = re.search(r"task ended: (\w+)", log)
    if ended:
        result["outcome"] = ended.group(1).lower()
    total = re.search(r"timing: task (.*)", log)
    if total:
        result.update({k: int(v) for k, v in re.findall(r"(\w+)=(\d+)", total.group(1))})
    for line in re.findall(r"timing: step (.*)", log):
        result["steps"].append({k: int(v) for k, v in re.findall(r"(\w+)=(\d+)", line)})
    cost = re.search(r"usage: .*?(under 1 cent|about \$(\d+\.\d+))", log)
    result["cost"] = float(cost.group(2)) if cost and cost.group(2) else (0.005 if cost else None)
    if result.get("requests") == 0:
        result["cost"] = 0.0
    result["ok"] = result["outcome"] == "completed" and bool(task["check"](device))
    result["shortcut"] = re.findall(r"shortcut: (.*)", log)
    task.get("after", lambda d: None)(device)
    return result


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--serial")
    parser.add_argument("--label", default="run")
    parser.add_argument("--tasks", help="any of " + ", ".join(TASKS))
    parser.add_argument("--repeat", type=int, default=1)
    parser.add_argument("--timeout", type=int, default=150)
    parser.add_argument("--provider", choices=["anthropic", "openai", "openrouter"], help="whose key and models to use")
    parser.add_argument("--model", help="one of the models the app offers for that provider")
    parser.add_argument("--effort", choices=["low", "medium", "high"])
    parser.add_argument("--fast", choices=["true", "false"], help="fast mode, on the models that have it")
    parser.add_argument("--long-edge", type=int, help="screenshot long edge in pixels")
    parser.add_argument("--warm", action="store_true", help="warm up before each task, as opening the microphone does")
    parser.add_argument("--instant", choices=["true", "false"], help="false sends every request to the model")
    parser.add_argument("--learned", action="store_true", help="run each task twice: by the model, then from its learned shortcut")
    parser.add_argument("--think", choices=["true", "false"], help="false turns thinking off where the model allows it")
    args = parser.parse_args()
    tasks = (args.tasks or (LEARNED_TASKS if args.learned else DEFAULT_TASKS)).split(",")
    if args.learned and "dnd" in tasks:
        parser.error("dnd ends as it began, so a repeat cannot be checked; use dnd_on")
    extras = "".join(
        f" {flag} {value}"
        for flag, value in (("--es provider", args.provider), ("--es model", args.model), ("--es effort", args.effort), ("--ez fast", args.fast),
                            ("--ei long_edge", args.long_edge), ("--ez think", args.think), ("--ez instant", args.instant))
        if value is not None
    ) + f" --ez shortcuts {'true' if args.learned else 'false'}"

    device = Device(args.serial)
    night, zen = device.night(), device.zen()
    results = []
    try:
        for name in tasks:
            for attempt in ["first", "repeat"] * args.repeat if args.learned else [""] * args.repeat:
                if attempt == "first":
                    device.shell(f"am broadcast -n {RECEIVER} -a {ACTION} --es forget '{TASKS[name]['say']}'")
                results.append(run(device, name, args.timeout, extras, args.warm))
                results[-1]["task"] = f"{name}, {attempt}" if attempt else name
                print("  ", results[-1]["task"], results[-1]["outcome"], "ok" if results[-1]["ok"] else "NOT VERIFIED",
                      results[-1].get("total"), *results[-1]["shortcut"], sep="  ", file=sys.stderr)
    finally:
        device.shell("cmd uimode night " + ("yes" if night else "no"))
        if zen == "0":
            device.shell("cmd notification set_dnd off")
        device.shell("am force-stop com.android.settings")
        device.shell("input keyevent KEYCODE_HOME")

    def sec(ms):
        return f"{ms / 1000:.1f}"

    # Time spent repeating saved steps belongs to neither the model nor any one action, so it has a column of its own.
    extra = ["Repeating s"] if args.learned else []
    columns = ["Task", "Result", "Total s", "Requests", "Actions", "Model s", "Screen s", "Acting s", "Settle s", *extra, "Other s", "Cost"]
    print(f"\n### {args.label}\n")
    print("| " + " | ".join(columns) + " |")
    print("| " + " | ".join("---" for _ in columns) + " |")
    for r in results:
        if "total" not in r:
            print(f"| {r['task']} | {r['outcome']} |" + " |" * (len(columns) - 2))
            continue
        cost = "" if r["cost"] is None else f"${r['cost']:.2f}"
        print(f"| {r['task']} | {'ok' if r['ok'] else r['outcome'] + ', not verified'} | {sec(r['total'])} | {r['requests']} | "
              f"{r['actions']} | {sec(r['model'])} | {sec(r['screen'])} | {sec(r['act'])} | {sec(r['settle'])} | "
              + (f"{sec(r.get('repeat', 0))} | " if args.learned else "") + f"{sec(r['other'])} | {cost} |")
    steps = [s for r in results for s in r["steps"]]
    done = [r for r in results if "total" in r]
    if steps and done:
        n = len(steps)
        avg = lambda key: sum(s[key] for s in steps) / n
        print(f"\nPer request, mean of {n}: first byte {avg('first_byte'):.0f} ms, full reply {avg('reply'):.0f} ms, "
              f"reading the screen {avg('observe'):.0f} ms, acting {avg('act'):.0f} ms, settle {avg('settle'):.0f} ms; "
              f"{avg('in'):.0f} input tokens ({avg('cached'):.0f} from cache), {avg('out'):.0f} output.")
        print(f"Sum: {sec(sum(r['total'] for r in done))} s for {len(done)} tasks, "
              f"{sum(1 for r in results if r['ok'])}/{len(results)} verified, "
              f"${sum(r['cost'] or 0 for r in results):.2f}.")
    if args.learned:
        print()
        for first, repeat in zip(results[::2], results[1::2]):
            if "total" in first and "total" in repeat:
                print(f"{first['task'].split(',')[0]}: {first['requests']} requests and {sec(first['total'])} s the first time, "
                      f"{repeat['requests']} requests and {sec(repeat['total'])} s the second time. "
                      f"Shortcut: {'; '.join(first['shortcut'] + repeat['shortcut']) or 'nothing logged'}.")
    else:
        print("\nLearned shortcuts are now off in the app. Switch them back on in Settings to use them.")


if __name__ == "__main__":
    main()
