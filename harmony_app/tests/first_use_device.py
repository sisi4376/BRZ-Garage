"""Check first-use consent on a fresh local HarmonyOS emulator with the signed app installed."""

import argparse
import json
import re
import subprocess
import time


BUNDLE = "com.brz.gauge.garage"
TITLE = "知情同意与版权声明"
AGREE = "同意并继续"


def descendants(node):
    yield node["attributes"]
    for child in node.get("children", []):
        yield from descendants(child)


def bounds(node):
    return tuple(map(int, re.findall(r"-?\d+", node["bounds"])))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--hdc", default="hdc")
    parser.add_argument("--target", required=True, help="Local emulator HDC endpoint, e.g. 127.0.0.1:5555")
    args = parser.parse_args()
    if not re.fullmatch(r"127\.0\.0\.1:\d+", args.target):
        parser.error("Use a local test emulator with no previous consent")

    def shell(*command):
        result = subprocess.run([args.hdc, "-t", args.target, "shell", *command],
                                capture_output=True, encoding="utf-8", check=True, timeout=40)
        return result.stdout.strip()

    def screen():
        path = "/data/local/tmp/brz_first_use_test.json"
        result = shell("uitest", "dumpLayout", "-p", path)
        if "fail" in result.lower():
            raise RuntimeError(result)
        return list(descendants(json.loads(shell("cat", path))))

    def find(nodes, text):
        return next((n for n in nodes if n.get("text") == text), None)

    def wait_for(text):
        deadline = time.monotonic() + 45
        last_error = ""
        while time.monotonic() < deadline:
            try:
                nodes = screen()
                if find(nodes, text):
                    return nodes
            except (subprocess.SubprocessError, ValueError, RuntimeError) as error:
                last_error = str(error)
            time.sleep(0.5)
        raise RuntimeError(f"Did not reach {text}. {last_error}")

    def tap(node):
        x1, y1, x2, y2 = bounds(node)
        shell("uitest", "uiInput", "click", str((x1 + x2) // 2), str((y1 + y2) // 2))

    def verify(expected):
        deadline = time.monotonic() + 12
        selection, agree = (), None
        while time.monotonic() < deadline:
            nodes = screen()
            boxes = [n for n in nodes if n.get("type") == "Checkbox"]
            selection = tuple(n.get("checked") == "true" for n in boxes)
            agree = find(nodes, AGREE)
            if agree and selection == expected and (agree["enabled"] == "true") == all(expected):
                return boxes, agree
            time.sleep(0.3)
        raise AssertionError(f"Expected {expected}, got {selection}, continue button: {agree}")

    def start():
        result = shell("aa", "start", "-a", "EntryAbility", "-b", BUNDLE)
        if "successfully" not in result:
            raise RuntimeError(result)

    shell("aa", "force-stop", BUNDLE)
    start()
    nodes = wait_for(TITLE)
    for _ in range(12):
        if find(nodes, AGREE):
            break
        x1, y1, x2, y2 = bounds(nodes[0])
        x = str((x1 + x2) // 2)
        height = y2 - y1
        shell("uitest", "uiInput", "swipe", x, str(y1 + height * 4 // 5),
              x, str(y1 + height // 4), "1000")
        nodes = screen()
    boxes, _ = verify((False, False))
    for index, expected in [(0, (True, False)), (1, (True, True)),
                            (0, (False, True)), (0, (True, True))]:
        tap(boxes[index])
        boxes, agree = verify(expected)
    tap(agree)
    nodes = wait_for("选择你的 BRZ")
    tap(find(nodes, "第一代 ZC6"))
    nodes = wait_for("保存 ZC6 6MT 并继续")
    tap(find(nodes, "自动挡 6AT"))
    save = "保存 ZC6 6AT 并继续"
    tap(find(wait_for(save), save))
    wait_for("开启应用权限")
    shell("aa", "force-stop", BUNDLE)
    start()
    nodes = wait_for("完成并进入车库")
    assert any("ZC6 6AT" in n.get("text", "") for n in nodes)
    tap(find(nodes, "完成并进入车库"))
    wait_for("我的BRZ STI")
    shell("aa", "force-stop", BUNDLE)
    start()
    wait_for("我的BRZ STI")
    print("PASS consent, vehicle selection, Quick Start resume, home and cold restart")


if __name__ == "__main__":
    main()
