#!/usr/bin/env python3
"""用 PAT 读取 GitHub Actions 运行状态与日志。

用法：
    export GH_PAT=github_pat_xxx
    python gh_runs.py                 # 列出最近 5 次运行
    python gh_runs.py watch           # 轮询直到最新一次运行结束
    python gh_runs.py logs <run_id>   # 拉某次运行的全部日志
"""
import io
import json
import os
import sys
import tempfile
import time
import urllib.error
import urllib.request
import zipfile

TOKEN = os.environ["GH_PAT"]
REPO = os.environ.get("GH_REPO", "baipinaaa/GSXNJ_carck")
API = "https://api.github.com"


def call(method, path, data=None, accept="application/vnd.github+json", raw=False):
    url = path if path.startswith("http") else API + path
    body = json.dumps(data).encode() if data is not None else None
    req = urllib.request.Request(url, data=body, method=method)
    req.add_header("Authorization", "Bearer " + TOKEN)
    req.add_header("Accept", accept)
    req.add_header("X-GitHub-Api-Version", "2022-11-28")
    if body:
        req.add_header("Content-Type", "application/json")
    with urllib.request.urlopen(req) as r:
        buf = r.read()
        if raw:
            return r.status, buf
        return r.status, (json.loads(buf) if buf else None)


def list_runs(limit=5):
    _, d = call("GET", f"/repos/{REPO}/actions/runs?per_page={limit}")
    runs = d.get("workflow_runs", [])
    if not runs:
        print("还没有任何运行记录")
        return []
    for r in runs:
        print(f"#{r['run_number']:<4} id={r['id']:<14} {r['status']:<11} "
              f"{str(r.get('conclusion')):<10} {r['head_sha'][:8]}  {r['created_at']}")
    return runs


def jobs(run_id):
    _, d = call("GET", f"/repos/{REPO}/actions/runs/{run_id}/jobs")
    out = []
    for j in d.get("jobs", []):
        print(f"\n[JOB] {j['name']}  status={j['status']} conclusion={j.get('conclusion')}")
        for s in j.get("steps", []):
            print(f"   - {s['number']}. {s['name']:<42} {s['status']:<11} {s.get('conclusion')}")
        out.append(j)
    return out


def download_logs(run_id):
    """日志接口返回 zip，这里直接解出来写到临时目录。

    注意：写到系统临时目录而不是当前工作目录 —— 之前把日志落在仓库根目录，
    随后 `git add -A` 就把它们一并提交了。日志是排查用的中间产物，不该进版本库。
    """
    try:
        _, buf = call("GET", f"/repos/{REPO}/actions/runs/{run_id}/logs",
                      accept="application/vnd.github+json", raw=True)
    except urllib.error.HTTPError as e:
        print(f"!! 取日志失败 HTTP {e.code}")
        return None
    zf = zipfile.ZipFile(io.BytesIO(buf))
    out_dir = os.environ.get("CI_LOG_DIR") or tempfile.gettempdir()
    os.makedirs(out_dir, exist_ok=True)
    out_path = os.path.join(out_dir, f"run_{run_id}_logs.txt")
    with open(out_path, "w", encoding="utf-8") as fh:
        for name in zf.namelist():
            fh.write(f"\n{'=' * 70}\n### {name}\n{'=' * 70}\n")
            fh.write(zf.read(name).decode("utf-8", "replace"))
    print(f"日志已写入 {out_path}（{os.path.getsize(out_path)} 字节）")
    return out_path


def watch(timeout=900, interval=15):
    """等最新一次运行结束，然后打印 job/step 结果和失败日志。"""
    _, d = call("GET", f"/repos/{REPO}/actions/runs?per_page=1")
    runs = d.get("workflow_runs", [])
    if not runs:
        print("没有运行记录")
        return 1
    run_id = runs[0]["id"]
    print(f"跟踪 run id={run_id}")
    deadline = time.time() + timeout
    while time.time() < deadline:
        _, r = call("GET", f"/repos/{REPO}/actions/runs/{run_id}")
        st, cc = r["status"], r.get("conclusion")
        print(f"  {time.strftime('%H:%M:%S')} status={st} conclusion={cc}")
        if st == "completed":
            jobs(run_id)
            if cc != "success":
                print("\n--- 拉取失败日志 ---")
                download_logs(run_id)
            return 0 if cc == "success" else 2
        time.sleep(interval)
    print("等待超时")
    return 1


def main():
    args = sys.argv[1:]
    if not args:
        list_runs()
    elif args[0] == "watch":
        return watch()
    elif args[0] == "jobs":
        jobs(args[1])
    elif args[0] == "logs":
        download_logs(args[1])
    else:
        print(__doc__)
    return 0


if __name__ == "__main__":
    sys.exit(main())
