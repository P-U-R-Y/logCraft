"""JaCoCo 결과(target/site/jacoco/jacoco.csv)를 표로 요약한다. CI 는 이 출력을 작업 요약에 붙인다."""
import csv
import sys
from collections import defaultdict
from pathlib import Path

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8")   # Windows 러너의 기본 출력 인코딩은 cp1252

path = Path(sys.argv[1] if len(sys.argv) > 1 else "target/site/jacoco/jacoco.csv")
rows = list(csv.DictReader(path.open(encoding="utf-8")))
pk = defaultdict(lambda: [0, 0, 0, 0])
for r in rows:
    a = pk[r["PACKAGE"].replace("dev.logcraft", "") or "(root)"]
    a[0] += int(r["LINE_MISSED"]); a[1] += int(r["LINE_COVERED"])
    a[2] += int(r["BRANCH_MISSED"]); a[3] += int(r["BRANCH_COVERED"])


def pct(miss, cov):
    return f"{cov / (miss + cov):.1%}" if miss + cov else "-"


tot = [sum(a[i] for a in pk.values()) for i in range(4)]
print("### 테스트 커버리지\n")
print("| 패키지 | 줄 | 분기 |\n| --- | --- | --- |")
for p, a in sorted(pk.items()):
    print(f"| `{p}` | {pct(a[0], a[1])} | {pct(a[2], a[3])} |")
print(f"| **전체** | **{pct(tot[0], tot[1])}** | **{pct(tot[2], tot[3])}** |")
