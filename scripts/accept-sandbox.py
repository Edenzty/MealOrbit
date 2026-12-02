"""Explicit Alipay sandbox acceptance through the local app. Never prints credentials/checkout tokens."""
import argparse
import base64
import json
import re
from pathlib import Path
import time
import urllib.error
import urllib.request
from uuid import uuid4

ROOT = Path(__file__).resolve().parents[1]
BASE = "http://127.0.0.1:8795"
STATE = ROOT / ".runtime/alipay/platform-acceptance.json"


def call(path, user="alice", method="GET", body=None):
    headers = {"Authorization": "Basic " + base64.b64encode((user + ":TakeawayDemo!2026").encode()).decode(), "X-Takeaway-Local": "1"}
    if body is not None:
        headers["Content-Type"] = "application/json"
    request = urllib.request.Request(BASE + path, method=method, headers=headers, data=json.dumps(body).encode() if body is not None else None)
    try:
        with urllib.request.urlopen(request, timeout=20) as response:
            return json.load(response)
    except urllib.error.HTTPError as failure:
        try:
            code = json.load(failure).get("error", "http_failure")
        except Exception:
            code = "http_failure"
        raise RuntimeError(f"Local sandbox endpoint HTTP {failure.code}: {code}") from None


def save(state):
    STATE.parent.mkdir(exist_ok=True)
    STATE.write_text(json.dumps(state, ensure_ascii=False, indent=2), encoding="utf-8")


def checkout(key):
    cart = call("/api/customer/cart?shopId=1")
    cart = call("/api/customer/cart", method="POST", body={"shopId": 1, "kind": "DISH", "referenceId": "N-SBX-001", "quantity": 1, "expectedVersion": cart["version"]})
    address = call("/api/customer/addresses")[0]
    assert cart["total_cents"] == 1
    return call("/api/customer/checkout", method="POST", body={"shopId": 1, "addressId": address["id"], "addressVersion": address["version"], "cartVersion": cart["version"], "expectedTotalCents": 1, "remark": "sandbox-only acceptance fixture", "requestKey": key, "simulateTimeout": False})


def main():
    global STATE
    parser = argparse.ArgumentParser()
    parser.add_argument("phase", choices=["prepare", "verify-paid", "refund", "verify-refund"])
    parser.add_argument("--confirm-sandbox", action="store_true")
    parser.add_argument("--new-web-order", action="store_true", help="Archive a locally closed one-cent acceptance order and create a fresh explicit test order.")
    parser.add_argument("--order-id", help="Verify an existing customer sandbox order without replacing the original one-cent fixture history.")
    args = parser.parse_args()
    if not args.confirm_sandbox:
        raise SystemExit("Requires --confirm-sandbox; only the fixed Alipay sandbox gateway is supported.")
    if args.order_id:
        if args.phase == "prepare" or args.new_web_order:
            parser.error("--order-id only verifies/refunds an existing order; it cannot prepare or replace an order.")
        if not re.fullmatch(r"ORD-[a-f0-9]{16}", args.order_id):
            parser.error("Invalid local order identifier.")
        STATE = ROOT / ".runtime/alipay" / ("acceptance-" + args.order_id + ".json")
    info = call("/api/public/integrations")
    assert info["payment"]["mode"] == "alipay-sandbox" and info["payment"]["sandbox_configured"]
    assert info["payment"]["gateway"] == "https://openapi-sandbox.dl.alipaydev.com/gateway.do"
    state = json.loads(STATE.read_text("utf-8")) if STATE.exists() else {"scope": "existing_customer_order_virtual_sandbox_only" if args.order_id else "one_cent_virtual_sandbox_only", "created_at": time.strftime("%Y-%m-%dT%H:%M:%S")}
    if args.order_id:
        order = call(f"/api/customer/orders/{args.order_id}")
        if state.get("web_order", {}).get("order_id", args.order_id) != args.order_id:
            raise SystemExit("Acceptance order identity changed.")
        if state.get("amount_cents", order["total_cents"]) != order["total_cents"]:
            raise SystemExit("Acceptance order amount changed.")
        state["web_order"] = {"order_id": args.order_id}
        state["amount_cents"] = order["total_cents"]
        save(state)
    if args.phase == "prepare":
        if args.new_web_order and "web_order" in state:
            old_id=state["web_order"]["order_id"]
            old=call(f"/api/customer/orders/{old_id}")
            assert old["total_cents"]==1 and old["status"] in {"CANCELLED","REJECTED"}, "Only an explicitly closed one-cent local acceptance order can be replaced."
            state.setdefault("previous_web_orders",[]).append({"web_order":state["web_order"],"web_entry":state.get("web_entry"),"local_status":old["status"],"provider_query":state.get("payment_query"),"provider_status":"see_provider_query_or_previous_failure","archived_at":time.strftime("%Y-%m-%dT%H:%M:%S")})
            for name in ("web_order","web_entry","payment_query","payment_query_repeat","refund","refund_repeat","verify-refund"):
                state.pop(name,None)
            save(state)
        shop = call("/api/merchant/shop", "north")
        call("/api/merchant/shop", "north", "PUT", {"expectedVersion": shop["version"], "open": True, "announcement": "支付宝沙箱验收，测试余额", "deliveryFeeCents": 0, "minimumCents": 0})
        dishes = call("/api/merchant/dishes", "north")
        if not any(d["sku"] == "N-SBX-001" for d in dishes):
            call("/api/merchant/dishes", "north", "POST", {"sku": "N-SBX-001", "name": "沙箱验收商品（1分）", "categoryId": "N-RICE", "priceCents": 1, "description": "Sandbox acceptance only, no real goods", "onSale": True, "initialStock": 10})
        if "qr_order" not in state:
            state["qr_order"] = checkout("sandbox-precreate-" + uuid4().hex)
            save(state)
        oid = state["qr_order"]["order_id"]
        if "precreate" not in state:
            state["precreate"] = call(f"/api/customer/orders/{oid}/sandbox-payment", method="POST", body={})
            save(state)
        if "web_order" not in state:
            state["web_order"] = checkout("sandbox-web-" + uuid4().hex)
            save(state)
        oid = state["web_order"]["order_id"]
        state["web_entry"] = call(f"/api/customer/orders/{oid}/sandbox-payment/page", method="POST", body={})
        state["phase"] = "awaiting_sandbox_buyer_payment"
        save(state)
        print(json.dumps({"sandbox_precreate_succeeded": True, "web_order_id": oid, "amount_cents": 1, "review_page": BASE + "/integrations.html", "next": "User pays with sandbox buyer account/virtual balance; credentials and signed URLs remain local."}, ensure_ascii=False))
        return
    oid = state["web_order"]["order_id"]
    if args.phase == "verify-paid":
        first = call(f"/api/customer/orders/{oid}/sandbox-payment/query", method="POST", body={})
        state["payment_query"] = first
        if first.get("status") == "PAID" or first.get("state") == "PAID":
            state["payment_query_repeat"] = call(f"/api/customer/orders/{oid}/sandbox-payment/query", method="POST", body={})
            assert state["payment_query_repeat"].get("replayed") is True
            state["phase"] = "provider_payment_confirmed"
        save(state)
        print(json.dumps({"order_id": oid, "payment": first, "phase": state["phase"]}, ensure_ascii=False))
        return
    if args.phase == "refund" and state.get("phase") != "provider_payment_confirmed":
        raise SystemExit("Verify actual provider payment before refund acceptance.")
    order = call(f"/api/merchant/orders/{oid}", "north")
    result = call(f"/api/merchant/orders/{oid}/sandbox-refund", "north", "POST", {"expectedVersion": order["version"], "reason": "沙箱验收：全额退款", "queryOnly": args.phase == "verify-refund"})
    state[args.phase] = result
    if result.get("refund_state") == "SUCCEEDED":
        repeated = call(f"/api/merchant/orders/{oid}/sandbox-refund", "north", "POST", {"expectedVersion": order["version"], "reason": "沙箱验收：全额退款", "queryOnly": True})
        assert repeated.get("replayed") is True
        state["refund_repeat"] = repeated
        state["stock_reconciliation"] = call("/api/merchant/stock-reconciliation", "north")
        assert state["stock_reconciliation"]["mismatches"] == 0
        state["phase"] = "provider_payment_and_refund_confirmed"
    save(state)
    print(json.dumps({"order_id": oid, "refund": result, "phase": state["phase"]}, ensure_ascii=False))


if __name__ == "__main__":
    main()
