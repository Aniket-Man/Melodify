import os, re, subprocess, time, xml.etree.ElementTree as ET
from pathlib import Path

pkg = "com.aniket.melodify.player"
temp = Path(os.environ["RUNNER_TEMP"])
def adb(*args, check=True, timeout=25):
    p = subprocess.run([str(Path(os.environ["ANDROID_HOME"]) / "platform-tools" / "adb"), *args], stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, check=check, timeout=timeout)
    return p.stdout.strip()
def view():
    adb("shell", "uiautomator", "dump", "/sdcard/melodify-ui.xml", check=False, timeout=15)
    raw = adb("shell", "cat", "/sdcard/melodify-ui.xml", check=False)
    try:
        return raw, list(ET.fromstring(raw).iter("node"))
    except ET.ParseError:
        return raw, []
def tap(node):
    l,t,r,b = map(int, re.findall(r"\d+", node.get("bounds","")))
    adb("shell","input","tap",str((l+r)//2),str((t+b)//2))
def crash():
    return adb("logcat","-d","-b","crash","-v","threadtime",check=False)
def checkpoint(mode, label):
    deadline = time.monotonic() + 45
    while time.monotonic() < deadline:
        crash_log = crash()
        (temp/f"guest-{mode}-crash.log").write_text(crash_log)
        foreground = adb("shell","dumpsys","activity","activities")
        resumed = [l for l in foreground.splitlines() if "ResumedActivity" in l or "topResumedActivity" in l]
        raw, nodes = view()
        (temp/f"guest-{mode}-{label}.xml").write_text(raw)
        if pkg in crash_log:
            raise AssertionError(f"{mode} {label}: Melodify crashed:\n{crash_log[:6000]}")
        if any("GrantPermissionsActivity" in l for l in resumed):
            permission_button = ("permission_allow_button", "permission_allow_foreground_only_button") if mode == "granted" else ("permission_deny_button", "permission_deny_and_dont_ask_again_button")
            choice = next((n for n in nodes if n.get("resource-id", "").split("/")[-1] in permission_button), None)
            if choice is not None:
                print(f"{mode} {label}: responding to Android permission prompt")
                tap(choice)
            time.sleep(1)
            continue
        if not any(pkg in l for l in resumed):
            raise AssertionError(f"{mode} {label}: Melodify not healthy in foreground: {resumed!r}")
        if any("Audiobooks" in n.get("text","") or "Audiobooks" in n.get("content-desc","") for n in nodes):
            print(f"PASS: {mode} {label}: Home is open")
            return
        if any(n.get("text", "").strip() == "Get better recommendations" for n in nodes):
            dismiss = next((n for n in nodes if n.get("text", "").strip() == "OK, thanks"), None)
            if dismiss is not None:
                print(f"{mode} {label}: dismissing optional recommendations dialog")
                tap(dismiss)
        time.sleep(1)
    raise AssertionError(f"{mode} {label}: missing Home Audiobooks tab")
def run_case(mode):
    adb("shell","pm","clear",pkg)
    adb("logcat","-c")
    if mode == "granted":
        for permission in ("POST_NOTIFICATIONS","RECORD_AUDIO"):
            adb("shell","pm","grant",pkg,"android.permission."+permission)
    adb("shell","am","start","-W","-n",pkg+"/com.aniket.melodify.app.MainActivity")
    deadline = time.monotonic()+105
    while time.monotonic() < deadline:
        raw, nodes = view()
        (temp/f"guest-{mode}-onboarding.xml").write_text(raw)
        if pkg in crash(): raise AssertionError(crash()[-12000:])
        deny = next((n for n in nodes if n.get("resource-id","").split("/")[-1] in ("permission_deny_button", "permission_deny_and_dont_ask_again_button")),None)
        if deny is not None:
            tap(deny)
            continue
        guest = next((n for n in nodes if n.get("text","").strip().lower()=="continue as guest"),None)
        if guest is not None:
            # Reproduce the reported closure before choosing any sign-in action.
            for _ in range(5):
                time.sleep(3)
                if pkg in crash(): raise AssertionError("Crash before Guest was tapped:\n" + crash()[-12000:])
                live = adb("shell","pidof",pkg,check=False)
                assert live, "Process disappeared while waiting on the guest screen before tapping."
            _, nodes = view()
            guest = next((n for n in nodes if n.get("text","").strip().lower()=="continue as guest"), None)
            assert guest is not None, "Guest sign-in screen disappeared before Guest was tapped."
            tap(guest)
            time.sleep(12)
            checkpoint(mode,"first-home")
            adb("shell","am","force-stop",pkg)
            adb("shell","am","start","-W","-n",pkg+"/com.aniket.melodify.app.MainActivity")
            time.sleep(10)
            checkpoint(mode,"relaunch")
            print("PASS: guest login and relaunch",mode)
            return
        time.sleep(1)
    raise AssertionError(f"{mode}: guest entry not found")
for _ in range(120):
    if adb("shell","getprop","sys.boot_completed",check=False,timeout=12) == "1": break
    time.sleep(3)
else: raise SystemExit("Emulator did not boot")
adb("shell","input","keyevent","82")
apps=list(Path("app/build/outputs/apk/release").rglob("*.apk"))
assert len(apps)==1, apps
adb("install", "-r", str(apps[0]), timeout=120)
failures=[]
for mode in ("granted","denied"):
    try: run_case(mode)
    except Exception as e:
        (temp/f"guest-{mode}-crash.log").write_text(crash())
        failures.append(str(e))
if failures: raise SystemExit("\n\n".join(failures))
