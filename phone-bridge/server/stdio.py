"""Local MCP adapter to the HTTPS broker."""
import asyncio
import base64
import os
import httpx
from mcp.server.fastmcp import FastMCP, Image
from .app import Action, Command, Package, Simple

mcp = FastMCP("Dots Phone Bridge Remote")


async def call(path, body=None):
    url = os.environ["BRIDGE_URL"].rstrip("/")
    if not url.startswith("https://"):
        raise ValueError("BRIDGE_URL debe usar HTTPS")
    async with httpx.AsyncClient(
        headers={"Authorization": "Bearer " + os.environ["BRIDGE_OPERATOR_KEY"]},
        timeout=30, follow_redirects=False,
    ) as client:
        response = await client.request("GET" if body is None else "POST", url + path, json=body)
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
    created = await call("/v1/operator/sessions/" + session_id + "/commands", command.model_dump())
    for _ in range(80):
        if created["state"] not in ("pending", "running"):
            return created
        await asyncio.sleep(0.25)
        created = await phone_result(created["id"])
    return created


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
