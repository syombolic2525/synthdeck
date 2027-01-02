from __future__ import annotations
import argparse, fnmatch, json, os, re, subprocess, sys
from pathlib import Path

DEFAULT_FORBIDDEN = [
    ".env", ".env.*", "**/.env", "**/.env.*",
    "**/*.pem", "**/*.key", "**/id_rsa", "**/id_ed25519",
    "**/*.jks", "**/*.keystore", "**/*.p12",
    "**/*PRIVATE*", "**/*private_key*",
    "**/*.safetensors", "**/*.ckpt", "**/*.pt", "**/*.pth", "**/*.onnx",
    "**/*.sqlite", "**/*.sqlite3", "**/*.duckdb",
]
SECRET_PATTERNS = [
    ("private_key", re.compile(r"-----BEGIN (?:RSA |EC |OPENSSH |DSA )?PRIVATE KEY-----")),
    ("github_token", re.compile(r"\bgh[opusr]_[A-Za-z0-9_]{20,}\b")),
    ("openai_key", re.compile(r"\bsk-[A-Za-z0-9_-]{20,}\b")),
    ("aws_access_key", re.compile(r"\b(?:AKIA|ASIA)[A-Z0-9]{16}\b")),
    ("bearer_token", re.compile(r"(?i)\bBearer\s+[A-Za-z0-9._~+/-]{24,}={0,2}\b")),
    ("jwt", re.compile(r"\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\b")),
    ("generic_secret_assignment", re.compile(r"(?i)\b(api[_-]?key|secret|token|password|passwd)\b\s*[:=]\s*['\"]?([A-Za-z0-9._~+/-]{16,})")),
]
BINARY_SUFFIX = {".pyc",".dll",".exe",".pyd",".png",".jpg",".jpeg",".gif",".mp4",".mov",".zip",".7z",".rar",".pdf",".parquet"}
TEXT_MAX = 2 * 1024 * 1024

def run(root: Path, args: list[str]) -> subprocess.CompletedProcess:
    return subprocess.run(args, cwd=str(root), text=True, capture_output=True, encoding="utf-8", errors="replace")

def load_policy(root: Path):
    p=root/".kanaame-git-policy.json"
    policy={"max_file_bytes":50*1024*1024,"forbidden_globs":[]}
    if p.is_file():
        value=json.loads(p.read_text(encoding="utf-8"))
        policy.update(value)
    return policy

def git_paths(root: Path, mode: str):
    if mode=="staged":
        p=run(root,["git","diff","--cached","--name-only","--diff-filter=ACMR","-z"])
    elif mode=="tracked":
        p=run(root,["git","ls-files","-z"])
    elif mode=="candidates":
        p=run(root,["git","ls-files","--cached","--others","--exclude-standard","-z"])
    else:
        raise ValueError(mode)
    if p.returncode != 0:
        raise RuntimeError(p.stderr.strip() or "git path enumeration failed")
    return [x for x in p.stdout.split("\0") if x]

def matches(path: str, patterns: list[str]):
    norm=path.replace("\\","/")
    return any(fnmatch.fnmatchcase(norm,p) or fnmatch.fnmatchcase("/"+norm,p) for p in patterns)

def scan(root: Path, mode: str):
    policy=load_policy(root)
    patterns=DEFAULT_FORBIDDEN + list(policy.get("forbidden_globs",[]))
    max_size=int(policy.get("max_file_bytes",50*1024*1024))
    findings=[]
    for rel in git_paths(root,mode):
        p=root/rel
        if not p.is_file():
            continue
        norm=rel.replace("\\","/")
        if matches(norm,patterns):
            findings.append({"path":norm,"kind":"forbidden_path"})
            continue
        try: size=p.stat().st_size
        except OSError:
            findings.append({"path":norm,"kind":"unreadable"})
            continue
        if size>max_size:
            findings.append({"path":norm,"kind":"oversize","bytes":size,"limit":max_size})
            continue
        if p.suffix.lower() in BINARY_SUFFIX or size>TEXT_MAX:
            continue
        try: text=p.read_text(encoding="utf-8",errors="replace")
        except OSError:
            findings.append({"path":norm,"kind":"unreadable"})
            continue
        for lineno,line in enumerate(text.splitlines(),1):
            hit=None
            for kind,rx in SECRET_PATTERNS:
                if rx.search(line):
                    hit=kind; break
            if hit:
                findings.append({"path":norm,"line":lineno,"kind":hit})
    result={"schema":"KANAAME_GIT_GUARD_V1","root":str(root),"mode":mode,"findings":findings,"ok":not findings}
    print(json.dumps(result,ensure_ascii=False,indent=2))
    return 0 if not findings else 3

def main():
    ap=argparse.ArgumentParser()
    ap.add_argument("--root",default=".")
    ap.add_argument("--mode",choices=["staged","tracked","candidates"],default="staged")
    a=ap.parse_args()
    return scan(Path(a.root).resolve(),a.mode)
if __name__=="__main__": raise SystemExit(main())
