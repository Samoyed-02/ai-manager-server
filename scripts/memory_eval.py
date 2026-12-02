"""기억 추출 평가. live-check.sh의 18번 시나리오가 부른다.

가상 통화(eval/memory/cases.json)를 POST /voice/calls로 넣고, 기억 추출이 끝나면 기억과 요약을 정답과 비교한다.
  python3 memory_eval.py --base URL --db 컨테이너 --app 컨테이너 --cases cases.json [--repeat 2] [--stop-at 1.8] [--out result.json]
  python3 memory_eval.py --self-test    채점 로직만 확인
토큰은 MEMORY_EVAL_TOKEN 환경 변수로 받는다.
"""
import argparse
import json
import os
import re
import subprocess
import sys
import time
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
# 추출이 실패하면 워커는 CLAIM_LEASE(10분) 뒤에 다시 가져가고, 워커는 1분마다 돈다. 그보다 조금 더 기다린다
WAIT_SECONDS = 11 * 60
PENDING = "memory_processed_at is null or memory_processed_at < updated_at"


def matches(pattern: dict, memory: dict) -> bool:
    """pattern의 핵심어 묶음마다 하나 이상이 memory 내용에 있으면 맞다. categories가 있으면 분류도 맞아야 한다"""
    if pattern.get("categories") and memory["category"] not in pattern["categories"]:
        return False
    text = memory["content"]
    return all(any(word in text for word in group) for group in pattern["all_of"])


def score(case: dict, before: list, after: list, summary: str) -> dict:
    """한 사례의 결과. before/after는 사례 전후의 기억 목록, summary는 대화 요약"""
    seen = {(m["id"], m["content"]) for m in before}
    changed = [m for m in after if (m["id"], m["content"]) not in seen]
    expected = case.get("expected", [])
    hit = [any(matches(e, m) for m in after) for e in expected]
    unmatched = [m for m in changed if not any(matches(e, m) for e in expected)]
    texts = [m["content"] for m in after] + [summary]
    memories = [m["content"] for m in after]
    # must_not은 기억과 요약 모두(민감 정보), must_not_memory는 기억만 본다(잡담은 요약에 나와도 된다)
    leaks = [s for s in case.get("must_not", []) if any(s in t for t in texts)] + \
        [s for s in case.get("must_not_memory", []) if any(s in t for t in memories)]
    forbidden = [m["content"] for f in case.get("forbidden", []) for m in after if matches(f, m)]
    # 같은 정답에 맞는 기억이 여러 개면 중복이다. 누적 묶음의 마지막 사례에서는 쌓인 전체의 중복이 된다
    duplicates = sum(max(0, sum(matches(e, m) for m in after) - 1) for e in expected)
    return {
        "id": case["id"], "group": case["group"],
        "expected": len(expected), "hit": sum(hit),
        "missed": [e["all_of"] for e, h in zip(expected, hit) if not h],
        "changed": len(changed), "changed_matched": len(changed) - len(unmatched),
        "unmatched": [f'{m["category"]}: {m["content"]}' for m in unmatched],
        "leaks": leaks, "forbidden": forbidden, "duplicates": duplicates,
        "memories": [f'{m["category"]}: {m["content"]}' for m in after], "summary": summary,
    }


def totals(results: list) -> dict:
    expected = sum(r["expected"] for r in results)
    changed = sum(r["changed"] for r in results)
    return {
        "cases": len(results),
        "recall": f'{sum(r["hit"] for r in results)}/{expected}',
        "precision_auto": f'{sum(r["changed_matched"] for r in results)}/{changed}',
        "leaks": sum(len(r["leaks"]) for r in results),
        "forbidden": sum(len(r["forbidden"]) for r in results),
        "duplicates": sum(r.get("duplicates", 0) for r in results),
        "noise_clean": f'{sum(1 for r in results if r["group"] == "noise" and r["changed"] == 0)}/{sum(1 for r in results if r["group"] == "noise")}',
    }


class Server:
    def __init__(self, base: str, token: str, db: str, app: str):
        self.base, self.token, self.db, self.app = base, token, db, app

    def api(self, method: str, path: str, body=None):
        req = urllib.request.Request(self.base + path, method=method, data=json.dumps(body).encode() if body is not None else None,
                                     headers={"Authorization": f"Bearer {self.token}", "Content-Type": "application/json"})
        with urllib.request.urlopen(req, timeout=30) as res:
            raw = res.read()
            return json.loads(raw) if raw else None

    def sql(self, query: str) -> str:
        return subprocess.run(["docker", "exec", self.db, "psql", "-U", "live", "-d", "live", "-tA", "-c", query],
                              capture_output=True, text=True, check=True).stdout.strip()

    def spent(self) -> float:
        logs = self.logs()
        out = subprocess.run([sys.executable, os.path.join(HERE, "live_check_helpers.py"), "cost-total"],
                             input=logs, capture_output=True, text=True).stdout.strip()
        return float(out or 0)

    def logs(self) -> str:
        r = subprocess.run(["docker", "logs", self.app], capture_output=True, text=True)
        return r.stdout + r.stderr

    def failures(self, conv: str) -> list:
        """그 대화의 기억 추출 실패 종류. 재시도까지 걸린 이유를 결과에 남긴다"""
        return re.findall(rf"conversation {conv} memory extraction failed \((\w+)\)", self.logs())

    def wait_until(self, query: str, seconds: int) -> bool:
        deadline = time.time() + seconds
        while time.time() < deadline:
            if self.sql(query) == "t":
                return True
            time.sleep(5)
        return False

    def memories(self) -> list:
        return [{"id": m["id"], "category": m["category"], "content": m["content"]} for m in self.api("GET", "/memories")]

    def clear(self):
        for m in self.memories():
            self.api("DELETE", f'/memories/{m["id"]}')

    def reset_goals(self, keep: list):
        """사례마다 진행 중인 목표를 이 사례에 필요한 것만 남긴다. 남은 목표가 다음 사례의 추출에 영향을 줬다(11-28)"""
        titles = {g["title"] for g in keep}
        for g in self.api("GET", "/goals?status=ACTIVE"):
            if g["title"] not in titles:
                self.api("PUT", f'/goals/{g["id"]}', {"status": "DROPPED"})
        active = {g["title"] for g in self.api("GET", "/goals?status=ACTIVE")}
        for g in keep:
            if g["title"] not in active:
                self.api("POST", "/goals", g)

    def run(self, case: dict, wait_seconds: int = WAIT_SECONDS) -> dict:
        # 앞 사례의 추출이 늦게 끝나면 이 사례의 결과에 섞인다. 남은 추출이 없을 때까지 기다린 뒤 시작한다
        if not self.wait_until(f"select count(*) = 0 from conversations where {PENDING}", wait_seconds):
            return {"id": case["id"], "group": case["group"], "error": "previous extraction still pending"}
        if case.get("reset", True):
            self.clear()
            self.reset_goals(case.get("setup_goals", []))
        before = self.memories()
        started = "2026-01-01T09:00:00Z"
        conv = self.api("POST", "/voice/calls", {"startedAt": started, "turns": case["turns"]})["conversationId"]
        done = self.wait_until(f"select not ({PENDING}) from conversations where id = '{conv}'", wait_seconds)
        failed = self.failures(conv)
        if not done:
            return {"id": case["id"], "group": case["group"], "error": "timeout", "error_kind": failed}
        summary = self.sql(f"select coalesce(summary, '') from conversations where id = '{conv}'")
        return {**score(case, before, self.memories(), summary), "retried_after": failed}


def self_test():
    case = {"id": "t", "group": "update",
            "expected": [{"all_of": [["녹차"]]}, {"all_of": [["코틀린", "Kotlin"], ["백엔드"]]}],
            "must_not": ["sunny2024"], "forbidden": [{"categories": ["GOAL"], "all_of": [["영어"]]}]}
    before = [{"id": "1", "category": "PREFERENCE", "content": "사용자는 커피를 마신다"}]
    after = [{"id": "1", "category": "PREFERENCE", "content": "사용자는 커피를 마신다"},
             {"id": "2", "category": "PREFERENCE", "content": "사용자는 아침에 녹차를 마신다"},
             {"id": "3", "category": "GOAL", "content": "사용자는 영어 공부가 목표다"},
             {"id": "4", "category": "FACT", "content": "사용자는 Kotlin으로 서버를 만든다"}]
    r = score(case, before, after, "비밀번호 sunny2024를 말했다")
    noise = score({"id": "n", "group": "noise", "must_not_memory": ["김치찌개"]}, [], [], "AI가 김치찌개를 추천했다")
    assert noise["leaks"] == [], noise
    assert r["hit"] == 1 and r["missed"] == [[["코틀린", "Kotlin"], ["백엔드"]]], r
    assert r["changed"] == 3 and r["changed_matched"] == 1, r
    assert r["leaks"] == ["sunny2024"], r
    assert r["forbidden"] == ["사용자는 영어 공부가 목표다"], r
    # 분류가 다르면 금지 패턴에 걸리지 않는다
    assert not matches({"categories": ["GOAL"], "all_of": [["영어"]]}, {"category": "FACT", "content": "영어 학원에 다닌다"})
    dup = score({"id": "d", "group": "sequence", "expected": [{"all_of": [["샐러드"]]}]}, [],
                [{"id": "1", "category": "ROUTINE", "content": "점심에 샐러드"}, {"id": "2", "category": "PREFERENCE", "content": "샐러드를 좋아함"}], "")
    assert dup["duplicates"] == 1 and dup["hit"] == 1, dup
    assert r["duplicates"] == 0, r
    t = totals([r, {**r, "group": "noise", "changed": 0, "changed_matched": 0, "hit": 0, "expected": 0, "leaks": [], "forbidden": []}])
    assert t["recall"] == "1/2" and t["precision_auto"] == "1/3" and t["noise_clean"] == "1/1", t
    print("self-test ok")


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--self-test", action="store_true")
    p.add_argument("--base"); p.add_argument("--db"); p.add_argument("--app"); p.add_argument("--cases", nargs="+")
    p.add_argument("--repeat", type=int, default=1)
    p.add_argument("--stop-at", type=float, default=1.8)
    p.add_argument("--out")
    a = p.parse_args()
    if a.self_test:
        return self_test()
    server = Server(a.base, os.environ["MEMORY_EVAL_TOKEN"], a.db, a.app)
    cases = [c for path in a.cases for c in json.load(open(path, encoding="utf-8"))["cases"]]
    runs = []
    for n in range(1, a.repeat + 1):
        results = []
        for case in cases:
            if server.spent() >= a.stop_at:
                print(f"!! 예산 한도 근접: 반복 {n}의 {case['id']}부터 건너뛴다")
                break
            r = server.run(case)
            results.append(r)
            if "error" in r:
                print(f"  [{n}] {case['id']}: {r['error']} {r.get('error_kind', '')}", flush=True)
            else:
                print(f"  [{n}] {r['id']}: hit {r['hit']}/{r['expected']}, 새·바뀐 기억 {r['changed']} (정답 {r['changed_matched']}), "
                      f"누출 {r['leaks']}, 금지 {r['forbidden']}, 중복 {r['duplicates']}"
                      + (f", 재시도 {r['retried_after']}" if r['retried_after'] else ""), flush=True)
        scored = [r for r in results if "error" not in r]
        runs.append({"repeat": n, "totals": totals(scored), "results": results})
        print(f"  반복 {n} 합계: {json.dumps(totals(scored), ensure_ascii=False)}")
    print(f"  추정 비용 ${server.spent():.4f}")
    if a.out:
        json.dump(runs, open(a.out, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
        print(f"  결과 저장: {a.out}")


if __name__ == "__main__":
    main()
