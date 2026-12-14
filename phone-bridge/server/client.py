"""Operator CLI. Credentials stay in environment variables."""
import argparse
import json
import os
import urllib.request


def request(path, body=None):
    base = os.environ["BRIDGE_URL"].rstrip("/")
    if not base.startswith("https://") and not base.startswith("http://127.0.0.1:"):
        raise ValueError("Usa HTTPS o localhost para pruebas")
    headers = {"Authorization": "Bearer " + os.environ["BRIDGE_OPERATOR_KEY"]}
    data = None
    if body is not None:
        headers["Content-Type"] = "application/json"
        data = json.dumps(body).encode()
    call = urllib.request.Request(base + path, data=data, headers=headers)
    with urllib.request.urlopen(call, timeout=45) as response:
        return json.load(response)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("pair")
    commands.add_parser("sessions")
    send = commands.add_parser("send")
    send.add_argument("session")
    send.add_argument("request_id")
    send.add_argument("action", help='JSON de la acción')
    send.add_argument("--package", default="com.dots.bridge",
                      choices=["com.dots.bridge", "com.alightcreative.motion"])
    send.add_argument("--wait", action="store_true", help="Espera el resultado en la misma petición")
    result = commands.add_parser("result")
    result.add_argument("command_id")
    args = parser.parse_args()
    if args.command == "pair":
        value = request("/v1/operator/pairing", {})
    elif args.command == "sessions":
        value = request("/v1/operator/sessions")
    elif args.command == "result":
        value = request("/v1/operator/commands/" + args.command_id)
    else:
        suffix = "?wait_ms=25000" if args.wait else ""
        value = request("/v1/operator/sessions/" + args.session + "/commands" + suffix, {
            "request_id": args.request_id, "expected_package": args.package,
            "action": json.loads(args.action),
        })
    print(json.dumps(value, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
