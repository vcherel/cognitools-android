# Builds the release APK, installs it on the connected phone and compiles it with its baseline
# profile. Stops before building when no phone is connected. --no-build installs the last build,
# --build-only makes it without a phone.
# The commit installed is written to build/deployed_commit, "dirty" when the tree had changes.
# --clean builds HEAD in a temporary worktree, leaving another session's uncommitted edits off the phone.
# With --build-only, that build is kept for a later --no-build.
import shutil
import signal
import subprocess
import sys
import tempfile
from pathlib import Path

from gradle import gradle
from phone import PACKAGE, adb

ROOT = Path(__file__).resolve().parent.parent
APK = ROOT / "app/build/outputs/apk/release/app-release.apk"
BUILT = APK.with_name("built_commit")
DEPLOYED = ROOT / "build/deployed_commit"


def head_commit():
    def git(*args):
        return subprocess.run(["git", *args], cwd=ROOT, capture_output=True, text=True).stdout.strip()

    commit = git("rev-parse", "HEAD")
    dirty = git("status", "--porcelain", "--untracked-files=no")
    return commit + (" dirty" if dirty else "")


def run(step, *cmd):
    print(step, flush=True)
    result = subprocess.run(cmd, cwd=ROOT, capture_output=True, text=True)
    if result.returncode != 0:
        print(result.stdout + result.stderr, flush=True)
        sys.exit(f"{step} failed")
    return result.stdout


def run_clean(build_only):
    # A kill sends SIGTERM, which ends Python without running the finally below: exit through it instead.
    signal.signal(signal.SIGTERM, lambda *_: sys.exit("deploy stopped"))
    tree = Path(tempfile.mkdtemp(prefix="cognitools-deploy-")) / "tree"
    run("creating a clean worktree", "git", "worktree", "add", "--detach", str(tree), "HEAD")
    try:
        shutil.copy(ROOT / "local.properties", tree)
        options = ["--build-only"] if build_only else []
        result = subprocess.run([sys.executable, str(tree / "src/deploy.py"), *options])
        if result.returncode != 0:
            sys.exit("clean build failed" if build_only else "clean deploy failed")
        made = [APK, BUILT] if build_only else [DEPLOYED]
        for file in made:
            file.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy(tree / file.relative_to(ROOT), file)
    finally:
        run("removing the worktree", "git", "worktree", "remove", "--force", str(tree))
        shutil.rmtree(tree.parent, ignore_errors=True)


def build():
    commit = head_commit()
    gradle("building 1/4", "assembleRelease")
    BUILT.write_text(commit + "\n")


def main():
    clean = "--clean" in sys.argv
    if "--build-only" in sys.argv:
        if clean:
            run_clean(build_only=True)
        else:
            build()
            print("built", flush=True)
        return
    devices = [line for line in adb("devices").splitlines()[1:] if line.strip().endswith("device")]
    if not devices:
        sys.exit("no phone connected")
    if clean:
        run_clean(build_only=False)
        return
    if "--no-build" not in sys.argv:
        build()
    run("installing 2/4", "adb", "install", "-r", str(APK))
    DEPLOYED.parent.mkdir(exist_ok=True)
    DEPLOYED.write_text(BUILT.read_text() if BUILT.exists() else "unknown\n")
    # Without the broadcast first, the compile below compiles an empty profile.
    run(
        "installing the profile 3/4",
        "adb",
        "shell",
        "am",
        "broadcast",
        "-a",
        "androidx.profileinstaller.action.INSTALL_PROFILE",
        f"{PACKAGE}/androidx.profileinstaller.ProfileInstallReceiver",
    )
    run("compiling 4/4", "adb", "shell", "cmd", "package", "compile", "-m", "speed-profile", "-f", PACKAGE)
    print("deployed", flush=True)


if __name__ == "__main__":
    main()
