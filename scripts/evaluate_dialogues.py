"""Replay frozen dialogue fixtures against an isolated NutriLog build."""
import argparse
from contextlib import ExitStack, contextmanager
from datetime import datetime, timedelta
import json
import os
from pathlib import Path
import re
import subprocess
from tempfile import TemporaryDirectory
import time
from zoneinfo import ZoneInfo

from evaluate import Client


@contextmanager
def service(jar, directory, live):
    log_path = Path(directory) / "server.log"
    with log_path.open("a") as log:
        offset = log.tell()
        profiles = "demo-auth,local-db" + (",live" if live else "")
        process = subprocess.Popen(["java", "-jar", jar, "--server.port=0",
                                    "--spring.profiles.active=" + profiles],
                                   cwd=directory, stdout=log, stderr=subprocess.STDOUT)
        try:
            for _ in range(120):
                with log_path.open() as reader:
                    reader.seek(offset)
                    match = re.search(r"Tomcat started on port (\d+)", reader.read())
                if match:
                    client = Client("http://127.0.0.1:" + match[1], timeout=70 if live else 5)
                    client.login("alice")
                    yield client
                    return
                if process.poll() is not None:
                    break
                time.sleep(.5)
            raise RuntimeError("NutriLog did not start")
        finally:
            process.terminate()
            try:
                process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()


def run_cases(client, cases, restart):
    results = []
    for case in cases:
        # Do not share an authentication cookie or CSRF token across cases.
        client = Client(client.base.removesuffix("/api/v1"), timeout=client.timeout)
        client.login("alice")
        session = client.call("/sessions", body={"title": case["id"]})["sessionId"]
        date = datetime.now(ZoneInfo("Asia/Shanghai")).date()
        date -= timedelta(days=case.get("daysAgo", 0))
        path = "/meals/daily?date=" + str(date)
        before = client.call(path)["records"]
        request_ids = []
        old_previews = []
        try:
            preview = None
            for turn, (message, expected) in enumerate(case["turns"], 1):
                if turn == case.get("restartBeforeTurn"):
                    client = restart()
                response = client.call(f"/sessions/{session}/messages", body={"message": message})
                request_ids.append(response["requestId"])
                if expected == "preview":
                    if preview: old_previews.append(preview["operationId"])
                    preview = response["preview"]
                    assert preview["status"] == "PENDING"
                elif expected:
                    assert expected in response["answer"], response["answer"]
            if case["id"].split("-")[1] == "5":
                old_previews.append(preview["operationId"])
            for operation in old_previews:
                client.refresh_csrf()
                old = client.call("/meals/previews/" + operation)
                assert old["status"] == "REVOKED", old["status"]
                client.call("/meals/previews/" + operation + "/confirm", expected=410, body={})
            assert client.call(path)["records"] == before, "unconfirmed meal was written"
            if "grams" in case:
                details = preview["details"]
                assert details["date"] == str(date), details
                assert details["mealType"] == case.get("mealType", "LUNCH"), details
                assert details["nutrition"]["foodId"] == case.get("foodId", 168935), details
                assert details["nutrition"]["weightGrams"] == case["grams"], details
            results.append({"id": case["id"], "pass": True, "requestIds": request_ids})
        except (AssertionError, KeyError, TypeError) as failure:
            results.append({"id": case["id"], "pass": False, "reason": str(failure),
                            "requestIds": request_ids})
        print(f"{case['id']}: {'PASS' if results[-1]['pass'] else 'FAIL'}", flush=True)
    return results, client


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=lambda path: str(Path(path).resolve(strict=True)))
    parser.add_argument("--live", action="store_true")
    parser.add_argument("--split", choices=("development", "holdout", "all"), default="all")
    parser.add_argument("--output", type=Path)
    parser.add_argument("--baseline", type=Path, help="same-mode report used to enforce the holdout gate")
    args = parser.parse_args()
    if args.live and not os.environ.get("DEEPSEEK_API_KEY"):
        parser.error("--live requires DEEPSEEK_API_KEY")
    cases = json.loads(Path(__file__).with_name("dialogue_cases.json").read_text())
    with TemporaryDirectory(prefix="nutrilog-dialogue-") as directory:
        with ExitStack() as app:
            def restart():
                app.close()
                return app.enter_context(service(args.jar, directory, args.live))

            client = restart()
            results = {}
            for split, items in cases.items():
                if args.split in (split, "all"):
                    results[split], client = run_cases(client, items, restart)
        logs = (Path(directory) / "server.log").read_text()
        calls = dict(re.findall(r"event=request_finished requestId=(\S+).*?modelCalls=(\d+)", logs))
        usage = {}
        for request_id, tokens in re.findall(r"event=model_usage requestId=(\S+) inputTokens=(\d+)", logs):
            usage.setdefault(request_id, []).append(int(tokens))
        summary = {}
        for split, items in results.items():
            ids = [request_id for item in items for request_id in item["requestIds"]]
            reported_tokens = [tokens for request_id in ids for tokens in usage.get(request_id, [])]
            summary[split] = {"passed": sum(item["pass"] for item in items), "total": len(items),
                              "averageModelCalls": sum(int(calls.get(i, 0)) for i in ids) / len(items),
                              "reportedTokenCalls": len(reported_tokens),
                              "averageInputTokens": sum(reported_tokens) / len(reported_tokens)
                              if reported_tokens else None}
        report = {"live": args.live, "summary": summary, "cases": results}
        if args.output:
            args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
        print(json.dumps(summary, ensure_ascii=False, indent=2))
        if args.baseline:
            baseline = json.loads(args.baseline.read_text())
            if baseline["live"] != args.live or "holdout" not in summary:
                parser.error("baseline must share the model mode and include the holdout split")
            passed = summary["holdout"]["passed"]
            if passed < 27 or passed <= baseline["summary"]["holdout"]["passed"]:
                raise SystemExit("Holdout gate failed")


if __name__ == "__main__":
    main()
