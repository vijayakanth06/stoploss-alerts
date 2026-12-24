import json
import urllib.request
import urllib.error
import pytest
from stoploss.server import serve


@pytest.fixture
def api(env):
    httpd = serve(env.svc, "127.0.0.1", 0, "t0k")
    base = f"http://127.0.0.1:{httpd.server_address[1]}"

    def call(method, path, body=None, token="t0k"):
        req = urllib.request.Request(base + path, method=method, data=None if body is None else json.dumps(body).encode(),
                                     headers={"X-Token": token, "Content-Type": "application/json"})
        try:
            with urllib.request.urlopen(req) as r:
                ct = r.headers.get("Content-Type", "")
                raw = r.read()
                return r.status, json.loads(raw) if "json" in ct else raw.decode()
        except urllib.error.HTTPError as e:
            return e.code, json.loads(e.read())
    yield call
    httpd.shutdown()


def test_page_is_public_but_api_needs_token(api):
    code, html = api("GET", "/", token="")
    assert code == 200 and "<title>" in html
    assert api("GET", "/api/state", token="wrong")[0] == 401


def test_crud_over_http(api, env):
    code, r = api("POST", "/api/positions", {"symbol": "SBIN", "buy": 800, "stop_pct": 6, "mode": "trail"})
    assert code == 201
    pid = r["id"]
    assert api("PUT", f"/api/positions/{pid}", {"buy": 810, "stop_pct": 5, "mode": "trail"})[0] == 200
    s = api("GET", "/api/state")[1]
    assert s["positions"][0]["buy"] == 810 and s["positions"][0]["stop"] == 769.5
    assert api("POST", f"/api/positions/{pid}/rearm")[0] == 200
    assert api("DELETE", f"/api/positions/{pid}")[0] == 200
    assert api("GET", "/api/state")[1]["positions"] == []


def test_bad_input_gets_a_plain_message(api):
    code, r = api("POST", "/api/positions", {"symbol": "SBIN", "buy": "", "stop_pct": 5})
    assert code == 400 and r["error"] == "Bought at is needed"


def test_suggest_and_test_alert(api, env):
    code, s = api("GET", "/api/suggest?symbol=SBIN")
    assert code == 200 and s["stop_pct"] == 7.0  # no history in tests: middle value
    code, r = api("POST", "/api/test-alert")
    assert r["sent"] is True and json.loads(env.sent[-1][1])["title"].startswith("Test alert")


def test_ipo_endpoints(api):
    code, r = api("POST", "/api/ipos", {"name": "Northwind Foods", "gmp": 18, "pe": 28, "industry_pe": 34})
    assert code == 201
    assert api("GET", "/api/state")[1]["ipos"][0]["insight"]["score"] is not None
    assert api("DELETE", f"/api/ipos/{r['id']}")[0] == 200
