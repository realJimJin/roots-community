"""Optional browser QA. Run python tools/browser_smoke.py with Playwright installed.

Use Playwright's Chromium or set CHROMIUM_PATH to a local Chromium executable.
Set ROOTS_SCALA_CP to test the JVM preview and its separate, authenticated pilot.
When unset, the test runs the Python reference. Both use a disposable database.
"""

import json
import os
import re
import sqlite3
import subprocess
import sys
from contextlib import closing, contextmanager
from http.server import HTTPServer
from pathlib import Path
from queue import Empty, Queue
from tempfile import TemporaryDirectory
from threading import Thread

from playwright.sync_api import expect, sync_playwright

ROOT = Path(__file__).resolve().parents[1]


@contextmanager
def application(db_path):
    classpath = os.getenv("ROOTS_SCALA_CP")
    if not classpath:
        sys.path.insert(0, str(ROOT))
        from roots.__main__ import handler
        with HTTPServer(("127.0.0.1", 0), handler(db_path)) as server:
            thread = Thread(target=server.serve_forever, daemon=True)
            thread.start()
            try:
                yield f"http://127.0.0.1:{server.server_port}"
            finally:
                server.shutdown()
                thread.join()
        return

    command = ["java", "-cp", classpath, "roots.Main", "--db", str(db_path),
               "serve", "--port", "0"]
    with subprocess.Popen(command, cwd=ROOT, stdout=subprocess.PIPE, text=True) as proc:
        started = Queue()
        reader = Thread(target=lambda: started.put(proc.stdout.readline()), daemon=True)
        reader.start()
        try:
            try:
                line = started.get(timeout=30)
            except Empty as exc:
                raise RuntimeError("Scala preview did not start within 30 seconds") from exc
            match = re.fullmatch(r"ROOTs local preview: (http://127[.]0[.]0[.]1:[1-9][0-9]*)", line.strip())
            if not match:
                raise RuntimeError(f"Unexpected Scala startup response: {line!r}")
            yield match.group(1)
        finally:
            if proc.poll() is None:
                proc.terminate()
                try:
                    proc.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    proc.kill()
                    proc.wait()
            reader.join(timeout=2)


def fits(page, width):
    # After a form navigation, the new HTML can exist before the CSS has loaded.
    page.wait_for_load_state("load")
    assert page.evaluate("document.styleSheets.length") > 0, page.url
    content_width = page.evaluate("document.documentElement.scrollWidth")
    assert content_width <= width, (page.url, content_width, width)


def check_view(browser, origin, width, height):
    errors = []
    context = browser.new_context(viewport={"width": width, "height": height},
                                  has_touch=width < 600, service_workers="block")

    def local_only(route):
        if route.request.url.startswith(origin + "/"):
            route.continue_()
        else:
            errors.append(route.request.url)
            route.abort()

    context.route("**/*", local_only)
    page = context.new_page()
    page.on("pageerror", lambda error: errors.append(str(error)))
    page.on("console", lambda item: errors.append(item.text) if
            "Content Security Policy" in item.text else None)
    page.set_default_timeout(5000)
    page.goto(origin + "/")
    expect(page.locator("article")).to_have_count(0)
    fits(page, width)

    page.goto(origin + "/sample")
    expect(page.locator("article")).to_have_count(11 if os.getenv("ROOTS_SCALA_CP") else 8)
    expect(page.locator("[data-pin]")).to_have_count(8 if os.getenv("ROOTS_SCALA_CP") else 7)
    fits(page, width)
    page.locator('[data-view="map"]').click()
    expect(page.locator("#map")).to_be_visible()
    viewport = page.locator(".viewport")
    before = page.locator(".land").evaluate("e => e.style.transform")
    viewport.press("+")
    viewport.press("ArrowLeft")
    assert page.locator(".land").evaluate("e => e.style.transform") != before
    page.locator("#fit").click()
    page.locator('[data-pin="sample-0"]').click()
    expect(page.locator("#pin-info")).to_contain_text("Chess club")
    fits(page, width)
    page.locator("#pin-info").click()
    expect(page.locator("#place-sample-0")).to_be_in_viewport()
    expect(page.locator("#place-sample-0")).to_be_focused()
    page.locator('[data-locate="sample-0"]').click()
    expect(page.locator("#pin-info")).to_be_focused()
    page.keyboard.press("Escape")
    expect(page.locator(".popup")).to_be_hidden()
    page.locator('[data-view="list"]').click()
    page.locator('select[name="resource_type"]').select_option("chess_club")
    page.get_by_role("button", name="Search", exact=True).click()
    expect(page.locator("article")).to_have_count(1)
    expect(page.locator("[data-pin]")).to_have_count(1)
    expect(page.locator("article h3")).to_have_text("Chess club")
    fits(page, width)

    if os.getenv("ROOTS_SCALA_CP"):
        page.goto(origin + "/sample")
        page.locator('[data-view="map"]').click()
        page.get_by_label("How to visit").select_option("delivery")
        page.get_by_role("button", name="Search", exact=True).click()
        expect(page.locator("article")).to_have_count(1)
        expect(page.locator("article")).to_contain_text("Delivers to Quincy")
        expect(page.locator("article")).to_be_visible()
        expect(page.locator("#map")).to_be_hidden()
        expect(page.locator("[data-pin]")).to_have_count(0)
        fits(page, width)
    page.goto(origin + "/submit")
    name = f"Private test fixture {width}"
    page.locator('[name="name"]').fill(name)
    page.locator('[name="resource_type"]').select_option("chess_club")
    page.locator('[name="town"]').select_option("Cambridge")
    page.locator('[name="category"]').select_option("Chess & recreation")
    page.locator('[name="website"]').fill("http://example.invalid")
    send = page.get_by_role("button", name="Send for review")
    send.click()
    expect(page.get_by_role("alert")).to_contain_text("HTTPS")
    expect(page.locator('[name="name"]')).to_have_value(name)
    expect(page.locator('[name="resource_type"]')).to_have_value("chess_club")
    fits(page, width)
    page.locator('[name="website"]').fill("https://example.invalid")
    send.click()
    expect(page.locator("h1")).to_have_text("Request received")
    for path in ("/", "/sample", "/export.json"):
        response = page.goto(origin + path)
        assert response.ok and name not in response.text(), path
        if path == "/export.json":
            assert response.json() == []
    context.close()
    assert not errors, errors
    print(f"Passed {width} × {height}")


def check_without_script(browser, origin):
    page = browser.new_page(java_script_enabled=False, viewport={"width": 320, "height": 720})
    page.goto(origin + "/sample")
    expect(page.locator("#map")).to_be_hidden()
    page.locator('select[name="town"]').select_option("Cambridge")
    page.get_by_role("button", name="Search", exact=True).click()
    expect(page.locator("article")).to_have_count(1)
    expect(page.locator("article")).to_contain_text("Cambridge")
    fits(page, 320)
    page.close()
    print("Passed list discovery with JavaScript disabled")


def check_pilot(browser, origin, invite, javascript):
    width = 390 if javascript else 320
    context = browser.new_context(viewport={"width": width, "height": 844},
                                  has_touch=True, java_script_enabled=javascript,
                                  service_workers="block")
    try:
        outside = []

        def local_only(route):
            if route.request.url.startswith(origin + "/"):
                route.continue_()
            else:
                outside.append(True)
                route.abort()

        context.route("**/*", local_only)
        page = context.new_page()
        page.set_default_timeout(5000)
        assert page.goto(origin + "/").status == 401
        expect(page.get_by_role("search")).to_have_count(0)
        expect(page.get_by_role("link", name="Source code")).to_be_visible()
        fits(page, width)

        def sign_in(code):
            page.get_by_label("Invitation code").fill(code)
            page.get_by_role("button", name="Sign in", exact=True).click()

        sign_in(invite)
        expect(page.get_by_role("button", name="Sign out")).to_be_visible()
        assert page.url == origin + "/"
        cookies = context.cookies()
        assert len(cookies) == 1, "Expected one private pilot cookie"
        cookie = cookies[0]
        assert cookie["name"].startswith("__Host-") and cookie["path"] == "/"
        assert cookie["secure"] and cookie["httpOnly"] and cookie["sameSite"] == "Strict"
        assert cookie["value"] != invite
        assert page.goto(origin + "/sample").ok
        expect(page.locator("article")).to_have_count(11 if os.getenv("ROOTS_SCALA_CP") else 8)
        if not javascript:
            expect(page.locator("#map")).to_be_hidden()
        fits(page, width)

        page.get_by_role("button", name="Sign out").click()
        expect(page.get_by_label("Invitation code")).to_be_visible()
        assert page.url == origin + "/login" and not context.cookies()
        assert page.goto(origin + "/").status == 401
        sign_in(invite)
        expect(page.get_by_role("alert")).to_be_visible()
        assert not page.get_by_label("Invitation code").input_value()
        assert not context.cookies() and not outside
    finally:
        context.close()
    print(f"Passed pilot sign-in, sign-out and one-use invite at {width}px "
          f"with JavaScript {'enabled' if javascript else 'disabled'}")


def pilot_checks(browser, path):
    def cli(command):
        return subprocess.run(["java", "-cp", os.environ["ROOTS_SCALA_CP"], "roots.Main",
                               "--db", str(path), command], cwd=ROOT, capture_output=True,
                              text=True, check=True, timeout=30).stdout

    cli("pilot-init")
    with application(path) as origin:
        for javascript in (True, False):
            check_pilot(browser, origin, json.loads(cli("invite"))["invite"], javascript)


def main():
    with TemporaryDirectory() as folder, sync_playwright() as playwright:
        db_path = Path(folder) / "qa.sqlite"
        sizes = [(320, 640), (390, 844), (800, 900), (1280, 800)]
        browser = playwright.chromium.launch(executable_path=os.getenv("CHROMIUM_PATH"))
        try:
            with application(db_path) as origin:
                for size in sizes:
                    check_view(browser, origin, *size)
                check_without_script(browser, origin)
            if os.getenv("ROOTS_SCALA_CP"):
                pilot_checks(browser, Path(folder) / "pilot.sqlite")
        finally:
            browser.close()
        with closing(sqlite3.connect(db_path)) as db:
            count = db.execute("SELECT count(*) FROM listings WHERE status='pending'").fetchone()[0]
            assert count == len(sizes), count


if __name__ == "__main__":
    main()
