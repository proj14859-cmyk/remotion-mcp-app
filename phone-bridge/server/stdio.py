"""Local MCP adapter to the HTTPS broker."""
import asyncio
import base64
import os
from contextlib import asynccontextmanager
import httpx
from mcp.server.fastmcp import FastMCP, Image
from .protocol import Action, Batch, Command, Package, Simple, Step

_client = None


@asynccontextmanager
async def lifespan(server):
    global _client
    async with httpx.AsyncClient(
        headers={"Authorization": "Bearer " + os.environ["BRIDGE_OPERATOR_KEY"]},
        timeout=40, follow_redirects=False,
    ) as client:
        _client = client
        try:
            yield {}
        finally:
            _client = None


mcp = FastMCP("Dots Phone Bridge Remote", lifespan=lifespan)


async def call(path, body=None):
    url = os.environ["BRIDGE_URL"].rstrip("/")
    if not url.startswith("https://"):
        raise ValueError("BRIDGE_URL debe usar HTTPS")
    if _client is None:
        raise RuntimeError("El cliente MCP no ha iniciado su sesión")
    response = await _client.request("GET" if body is None else "POST", url + path, json=body)
    response.raise_for_status()
    return response.json()


@mcp.tool()
async def phone_pairing_code() -> dict:
    """Genera un código que el usuario debe introducir en la app."""
    return await call("/v1/operator/pairing", {})


@mcp.tool()
async def phone_sessions() -> list[dict]:
    """Consulta las sesiones vinculadas y su estado."""
    return await call("/v1/operator/sessions")


@mcp.tool()
async def phone_action(session_id: str, expected_package: Package,
                       action: Action, request_id: str) -> dict:
    """Envía una acción. Reutiliza request_id para un intento incierto."""
    command = Command(request_id=request_id, expected_package=expected_package, action=action)
    created = await call("/v1/operator/sessions/" + session_id + "/commands?wait_ms=25000",
                         command.model_dump(exclude_none=True))
    if created["state"] in ("pending", "running"):
        return await call("/v1/operator/commands/" + created["id"] + "?wait_ms=25000")
    return created


@mcp.tool()
async def phone_batch(session_id: str, expected_package: Package, steps: list[Step],
                      request_id: str, timeout_ms: int = 12000,
                      screenshot_after: bool = True) -> dict:
    """Ejecuta pasos locales con comprobaciones. Consulta el estado antes de repetir un lote parcial."""
    plan = Batch(type="batch", steps=steps, timeout_ms=timeout_ms, screenshot_after=screenshot_after)
    return await phone_action(session_id, expected_package, plan, request_id)


@mcp.tool()
async def phone_result(command_id: str) -> dict:
    """Consulta un resultado sin volver a ejecutar la acción."""
    return await call("/v1/operator/commands/" + command_id)


@mcp.tool()
async def phone_screenshot(session_id: str, expected_package: Package, request_id: str) -> list:
    """Captura actual. Reutiliza request_id para consultar una captura previa."""
    value = await phone_action(session_id, expected_package, Simple(type="screenshot"), request_id)
    result = value.get("result")
    if result and result["ok"] and result["data"].get("image_base64"):
        return [Image(data=base64.b64decode(result["data"]["image_base64"], validate=True),
                      format="jpeg").to_image_content()]
    return [{"type": "text", "text": str(value)}]


if __name__ == "__main__":
    mcp.run(transport="stdio")
