"""HTTPS broker and MCP endpoint for a user-started Android control session."""
import asyncio
import base64
from contextlib import asynccontextmanager
import hmac
import json
import os
from pathlib import Path
import time
from typing import Annotated, Literal
import uuid

from fastapi import FastAPI, Header, HTTPException, Request
from fastapi.responses import JSONResponse
from mcp.server.fastmcp import FastMCP, Image
from mcp.server.transport_security import TransportSecuritySettings
from pydantic import BaseModel, ConfigDict, Field
from starlette.concurrency import run_in_threadpool

from .store import BridgeError, Store

Coordinate = Annotated[float, Field(ge=0, le=1, allow_inf_nan=False)]
Package = Literal["com.alightcreative.motion", "com.dots.bridge"]


class StrictModel(BaseModel):
    model_config = ConfigDict(extra="forbid")


class Tap(StrictModel):
    type: Literal["tap"]
    x: Coordinate
    y: Coordinate
    duration_ms: int = Field(default=80, ge=40, le=1500)


class Swipe(StrictModel):
    type: Literal["swipe"]
    x: Coordinate
    y: Coordinate
    end_x: Coordinate
    end_y: Coordinate
    duration_ms: int = Field(default=500, ge=100, le=2000)


class Simple(StrictModel):
    type: Literal["screenshot", "tree", "back"]


class SetText(StrictModel):
    type: Literal["text"]
    text: str = Field(min_length=1, max_length=2000)


Action = Annotated[Tap | Swipe | Simple | SetText, Field(discriminator="type")]


class Command(StrictModel):
    request_id: str = Field(min_length=1, max_length=80, pattern=r"^[a-zA-Z0-9_-]+$")
    expected_package: Package
    action: Action


class PairRequest(StrictModel):
    code: str = Field(min_length=8, max_length=8, pattern=r"^[0-9a-fA-F]{8}$")
    name: str = Field(min_length=1, max_length=60)


class Result(StrictModel):
    ok: bool
    data: dict = Field(default_factory=dict)
    error: str | None = Field(default=None, max_length=300)


def bearer(value):
    if not value or not value.startswith("Bearer "):
        raise BridgeError(401, "Falta autenticación")
    return value[7:]


def create_app(store=None, operator_key=None, allowed_origins=None):
    key = operator_key or os.environ.get("BRIDGE_OPERATOR_KEY", "")
    if len(key) < 32:
        raise RuntimeError("Configura BRIDGE_OPERATOR_KEY con al menos 32 caracteres")
    if store is None:
        path = Path(os.environ.get("BRIDGE_DB", "./data/bridge.sqlite3"))
        path.parent.mkdir(parents=True, exist_ok=True)
        store = Store(str(path))
    origins = allowed_origins if allowed_origins is not None else [
        value.strip() for value in os.environ.get("BRIDGE_ALLOWED_ORIGINS", "").split(",") if value.strip()
    ]
    hosts = ["127.0.0.1:*", "localhost:*", "testserver"]
    public_host = os.environ.get("BRIDGE_PUBLIC_HOST") or os.environ.get("RENDER_EXTERNAL_HOSTNAME")
    if public_host:
        hosts.append(public_host)
    mcp = FastMCP(
        "Dots Phone Bridge",
        instructions="Controla únicamente una sesión iniciada en el teléfono. Observa antes de actuar. Las coordenadas son fracciones de la pantalla completa. Espera cada resultado y consulta de nuevo si una acción queda sin confirmar.",
        stateless_http=True, json_response=True, streamable_http_path="/",
        transport_security=TransportSecuritySettings(
            enable_dns_rebinding_protection=True, allowed_hosts=hosts, allowed_origins=origins
        ),
    )

    @mcp.tool()
    def phone_sessions() -> list[dict]:
        """Lista sesiones vinculadas sin exponer sus credenciales."""
        return store.sessions()

    @mcp.tool()
    def phone_pairing_code() -> dict:
        """Genera un código temporal para que el usuario lo introduzca en su teléfono."""
        return store.pairing_code()

    @mcp.tool()
    async def phone_action(session_id: str, expected_package: Package, action: Action,
                           request_id: str) -> dict:
        """Envía una acción y espera su resultado. Reutiliza request_id si consultas un intento incierto; nunca repitas el gesto a ciegas."""
        command = Command(request_id=request_id, expected_package=expected_package, action=action)
        created = store.submit(session_id, request_id, command.model_dump(exclude={"request_id"}))
        return await wait_result(created["id"])

    @mcp.tool()
    def phone_result(command_id: str) -> dict:
        """Consulta una acción ya enviada sin ejecutarla otra vez."""
        return store.get_command(command_id)

    @mcp.tool()
    async def phone_screenshot(session_id: str, expected_package: Package) -> list:
        """Obtiene una imagen actual. Solo funciona con la app permitida en primer plano."""
        created = store.submit(session_id, uuid.uuid4().hex,
                               {"expected_package": expected_package, "action": {"type": "screenshot"}})
        result = await wait_result(created["id"])
        content = result.get("result")
        if result["state"] == "done" and content and content["ok"]:
            image_data = content["data"].get("image_base64")
            if image_data:
                image = Image(data=base64.b64decode(image_data, validate=True), format="jpeg")
                return [image.to_image_content(), {
                    "type": "text",
                    "text": json.dumps({k: v for k, v in content["data"].items() if k != "image_base64"}),
                }]
        return [{"type": "text", "text": json.dumps(result)}]

    async def wait_result(command_id):
        deadline = time.monotonic() + 22
        while True:
            result = await run_in_threadpool(store.get_command, command_id)
            if result["state"] not in ("pending", "running") or time.monotonic() > deadline:
                return result
            await asyncio.sleep(0.25)

    @asynccontextmanager
    async def lifespan(app):
        async with mcp.session_manager.run():
            yield

    app = FastAPI(title="Dots Phone Bridge", version="0.1.0", lifespan=lifespan)
    app.state.store = store
    app.state.mcp = mcp
    pair_attempts = {}
    rate_lock = asyncio.Lock()

    @app.middleware("http")
    async def boundary(request: Request, call_next):
        origin = request.headers.get("origin")
        if origin and origin not in origins:
            return JSONResponse({"detail": "Origen no permitido"}, status_code=403)
        body = await request.body()
        if len(body) > 4_000_000:
            return JSONResponse({"detail": "Petición demasiado grande"}, status_code=413)
        if request.url.path.startswith(("/v1/operator", "/mcp")):
            supplied = request.headers.get("authorization", "")
            if not hmac.compare_digest(supplied, "Bearer " + key):
                return JSONResponse({"detail": "No autorizado"}, status_code=401)
        if request.url.path == "/v1/pair":
            address = request.client.host if request.client else "unknown"
            async with rate_lock:
                now = time.monotonic()
                for ip in list(pair_attempts):
                    pair_attempts[ip] = [stamp for stamp in pair_attempts[ip] if now - stamp < 60]
                    if not pair_attempts[ip]:
                        del pair_attempts[ip]
                attempts = pair_attempts.setdefault(address, [])
                if len(attempts) >= 10 or len(pair_attempts) > 1000:
                    return JSONResponse({"detail": "Espera un minuto antes de reintentar"}, status_code=429)
                attempts.append(now)
        response = await call_next(request)
        response.headers["Cache-Control"] = "no-store"
        return response

    @app.exception_handler(BridgeError)
    async def bridge_error(request, error):
        return JSONResponse({"detail": str(error)}, status_code=error.status)

    @app.get("/health")
    def health():
        return {"status": "ok", "version": "0.1.0"}

    @app.post("/v1/operator/pairing")
    def pairing():
        return store.pairing_code()

    @app.get("/v1/operator/sessions")
    def sessions():
        return store.sessions()

    @app.post("/v1/pair")
    def pair(body: PairRequest):
        return store.pair(body.code, body.name)

    @app.post("/v1/device/start")
    def start(authorization: str | None = Header(default=None)):
        return store.activate(bearer(authorization))

    @app.post("/v1/device/stop")
    def stop(authorization: str | None = Header(default=None)):
        return store.stop(bearer(authorization))

    @app.get("/v1/device/next")
    def next_command(authorization: str | None = Header(default=None)):
        return store.next_command(bearer(authorization))

    @app.post("/v1/device/results/{command_id}")
    def result(command_id: str, body: Result, authorization: str | None = Header(default=None)):
        encoded = body.data.get("image_base64")
        if encoded:
            try:
                raw = base64.b64decode(encoded, validate=True)
                if len(raw) > 2_500_000 or not raw.startswith(b"\xff\xd8"):
                    raise ValueError()
            except (ValueError, TypeError):
                raise HTTPException(422, "Captura inválida")
        return store.complete(bearer(authorization), command_id, body.model_dump())

    @app.post("/v1/operator/sessions/{session_id}/commands")
    def submit(session_id: str, body: Command):
        return store.submit(session_id, body.request_id, body.model_dump(exclude={"request_id"}))

    @app.get("/v1/operator/commands/{command_id}")
    def get_result(command_id: str):
        return store.get_command(command_id)

    app.mount("/mcp", mcp.streamable_http_app())
    return app
