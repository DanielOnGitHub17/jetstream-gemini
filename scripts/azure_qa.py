"""Ask Azure OpenAI questions using the repository's .env (no dependencies).

echo "sdk.dir=/path/to/Android/Sdk" > local.properties
.\gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk

Usage: python scripts/azure_qa.py "What is photosynthesis?"
       python scripts/azure_qa.py  # interactive questions; type exit to quit
"""

import argparse
import json
import os
from pathlib import Path
import sys
import urllib.error
import urllib.request


def load_env():
    path = Path(__file__).resolve().parents[1] / ".env"
    if path.exists():
        for line in path.read_text(encoding="utf-8-sig").splitlines():
            line = line.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            name, value = line.split("=", 1)
            os.environ.setdefault(name.strip(), value.strip().strip("\"'"))


def ask(question, endpoint, key, model):
    payload = json.dumps({"model": model, "input": question}).encode("utf-8")
    request = urllib.request.Request(
        endpoint,
        data=payload,
        headers={"Content-Type": "application/json", "api-key": key},
        method="POST",
    )
    with urllib.request.urlopen(request, timeout=120) as response:
        result = json.load(response)
    answer = "\n".join(
        part["text"]
        for item in result.get("output", [])
        for part in item.get("content", [])
        if part.get("type") == "output_text"
    )
    if not answer:
        raise ValueError(
            "No text answer returned (status: %s)." % result.get("status", "unknown")
        )
    return answer


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("question", nargs="?", help="Omit for interactive questions.")
    args = parser.parse_args()
    load_env()
    endpoint = os.environ.get("AZURE_OPENAI_ENDPOINT", "").strip()
    key = os.environ.get("AZURE_OPENAI_API_KEY", "").strip()
    model = os.environ.get("AZURE_OPENAI_DEPLOYMENT", "").strip()
    if not endpoint or not key or not model or model == "YOUR_DEPLOYMENT_NAME":
        parser.error(
            "Set AZURE_OPENAI_ENDPOINT, AZURE_OPENAI_API_KEY and AZURE_OPENAI_DEPLOYMENT in .env."
        )

    while True:
        question = (
            args.question if args.question is not None else input("You: ").strip()
        )
        if not question or question.lower() in {"exit", "quit"}:
            break
        try:
            print(ask(question, endpoint, key, model))
        except urllib.error.HTTPError as exc:
            print(
                f"Azure request failed (HTTP {exc.code}). Check the key, endpoint and deployment name.",
                file=sys.stderr,
            )
            return 1
        except (urllib.error.URLError, TimeoutError, ValueError) as exc:
            print(f"Request failed: {exc}", file=sys.stderr)
            return 1
        if args.question is not None:
            break
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except (KeyboardInterrupt, EOFError):
        print()
