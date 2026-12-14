"""Validated v0.2 commands, with backwards-compatible atomic actions."""
from typing import Annotated, Literal
from pydantic import BaseModel, ConfigDict, Field, model_validator

Coordinate = Annotated[float, Field(ge=0, le=1, allow_inf_nan=False)]
Package = Literal["com.alightcreative.motion", "com.dots.bridge"]
Capability = Literal["batch", "selectors", "wait_for", "metrics", "long_poll"]


class StrictModel(BaseModel):
    model_config = ConfigDict(extra="forbid")


class Selector(StrictModel):
    resource_id: str | None = Field(default=None, min_length=1, max_length=180)
    text: str | None = Field(default=None, min_length=1, max_length=2000)
    description: str | None = Field(default=None, min_length=1, max_length=180)
    class_name: str | None = Field(default=None, min_length=1, max_length=180)
    editable: bool | None = None
    focused: bool | None = None

    @model_validator(mode="after")
    def specific(self):
        if not (self.resource_id or self.text or self.description
                or (self.editable is True and self.focused is True)):
            raise ValueError("Selecciona por id, texto, descripción o campo editable enfocado")
        return self


class Condition(StrictModel):
    selector: Selector
    exists: bool = True
    text_equals: str | None = Field(default=None, max_length=2000)
    timeout_ms: int = Field(default=1500, ge=0, le=4000)

    @model_validator(mode="after")
    def coherent(self):
        if not self.exists and self.text_equals is not None:
            raise ValueError("Una condición de ausencia no puede comparar texto")
        return self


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
    selector: Selector | None = None


class Click(StrictModel):
    type: Literal["click"]
    selector: Selector


class WaitFor(StrictModel):
    type: Literal["wait_for"]
    condition: Condition


AtomicAction = Annotated[Tap | Swipe | Simple | SetText | Click | WaitFor, Field(discriminator="type")]


class Step(StrictModel):
    action: AtomicAction
    before: Condition | None = None
    after: Condition | None = None
    settle_ms: int = Field(default=80, ge=0, le=1000)

    @model_validator(mode="after")
    def guarded(self):
        if self.action.type in ("screenshot", "tree"):
            raise ValueError("Solicita una sola captura al terminar el lote")
        if self.action.type in ("tap", "swipe", "back") and self.before is None:
            raise ValueError("Los pasos por coordenadas o volver requieren condición before")
        if self.action.type == "text" and self.action.selector is None:
            raise ValueError("La escritura en un lote requiere un selector explícito")
        return self


class Batch(StrictModel):
    type: Literal["batch"]
    steps: list[Step] = Field(min_length=1, max_length=20)
    timeout_ms: int = Field(default=12000, ge=500, le=20000)
    screenshot_after: bool = True


Action = Annotated[Tap | Swipe | Simple | SetText | Click | WaitFor | Batch, Field(discriminator="type")]


def selectors_in(action):
    if isinstance(action, Batch):
        for step in action.steps:
            yield from selectors_in(step.action)
            for condition in (step.before, step.after):
                if condition:
                    yield condition.selector
    elif isinstance(action, (Click, SetText)) and action.selector:
        yield action.selector
    elif isinstance(action, WaitFor):
        yield action.condition.selector


class Command(StrictModel):
    request_id: str = Field(min_length=1, max_length=80, pattern=r"^[a-zA-Z0-9_-]+$")
    expected_package: Package
    action: Action

    @model_validator(mode="after")
    def scope(self):
        for selector in selectors_in(self.action):
            if selector.resource_id and not selector.resource_id.startswith(self.expected_package + ":id/"):
                raise ValueError("El identificador debe pertenecer a la aplicación esperada")
        return self


class PairRequest(StrictModel):
    code: str = Field(min_length=8, max_length=8, pattern=r"^[0-9a-fA-F]{8}$")
    name: str = Field(min_length=1, max_length=60)
    client_version: str = Field(default="0.1.0", min_length=1, max_length=24)
    capabilities: list[Capability] = Field(default_factory=list, max_length=5)


class Result(StrictModel):
    ok: bool
    data: dict = Field(default_factory=dict)
    error: str | None = Field(default=None, max_length=300)


def required_capabilities(payload):
    action = payload["action"]
    required = set()
    if action["type"] == "batch":
        required.add("batch")
        actions = [step["action"] for step in action["steps"]]
        if any(step.get("before") or step.get("after") for step in action["steps"]):
            required.add("wait_for")
            required.add("selectors")
    else:
        actions = [action]
    for item in actions:
        if item.get("selector"):
            required.add("selectors")
        if item["type"] == "wait_for":
            required.update(("wait_for", "selectors"))
    return required
