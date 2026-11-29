"""Input schemas for the only toolset exposed by the Urba profile.

The plugin deliberately models only business arguments. Session identity is
added by the Hermes runtime and technical identifiers are resolved by Urbana
Connect, never by the model.
"""

from __future__ import annotations

from dataclasses import dataclass
from typing import Any, Mapping


def _string(payload: Mapping[str, Any], key: str, *, required: bool = True) -> str | None:
    value = payload.get(key)
    if value is None and not required:
        return None
    if not isinstance(value, str) or not value.strip():
        raise ValueError(f"{key} must be a non-empty string")
    return value.strip()


def _integer(payload: Mapping[str, Any], key: str) -> int:
    value = payload.get(key)
    if isinstance(value, bool) or not isinstance(value, int):
        raise ValueError(f"{key} must be a positive integer")
    if value < 1:
        raise ValueError(f"{key} must be a positive integer")
    return value


def _optional_string(payload: Mapping[str, Any], key: str) -> str | None:
    value = payload.get(key)
    if value is None:
        return None
    if not isinstance(value, str):
        raise ValueError(f"{key} must be a string")
    return value.strip() or None


@dataclass(frozen=True)
class GetCustomerProfileInput:
    @classmethod
    def from_payload(cls, payload: Mapping[str, Any]) -> "GetCustomerProfileInput":
        _reject_identifiers(payload)
        return cls()


@dataclass(frozen=True)
class UpdateCustomerFactInput:
    fact_type: str
    value: Any
    evidence: str
    confidence: str

    @classmethod
    def from_payload(cls, payload: Mapping[str, Any]) -> "UpdateCustomerFactInput":
        _reject_identifiers(payload)
        if "value" not in payload:
            raise ValueError("value is required")
        confidence = _string(payload, "confidence")
        if confidence not in {"CONFIRMED", "TENTATIVE"}:
            raise ValueError("confidence must be CONFIRMED or TENTATIVE")
        return cls(
            _string(payload, "factType"),
            payload["value"],
            _string(payload, "evidence"),
            confidence,
        )


@dataclass(frozen=True)
class ListAvailableServicesInput:
    @classmethod
    def from_payload(cls, payload: Mapping[str, Any]) -> "ListAvailableServicesInput":
        _reject_identifiers(payload)
        return cls()


@dataclass(frozen=True)
class PrepareTermsInput:
    service_type: str

    @classmethod
    def from_payload(cls, payload: Mapping[str, Any]) -> "PrepareTermsInput":
        _reject_identifiers(payload)
        return cls(_string(payload, "serviceType"))


@dataclass(frozen=True)
class CollectFiscalDataInput:
    person_type: str
    name: str
    tax_id: str
    email: str
    postal_code: str
    street: str
    number: str
    complement: str | None
    district: str
    city: str
    state: str
    country: str | None

    @classmethod
    def from_payload(cls, payload: Mapping[str, Any]) -> "CollectFiscalDataInput":
        _reject_identifiers(payload)
        person_type = _string(payload, "personType").upper()
        if person_type not in {"PF", "PJ"}:
            raise ValueError("personType must be PF or PJ")
        return cls(
            person_type,
            _string(payload, "name"),
            _string(payload, "taxId"),
            _string(payload, "email"),
            _string(payload, "postalCode"),
            _string(payload, "street"),
            _string(payload, "number"),
            _optional_string(payload, "complement"),
            _string(payload, "district"),
            _string(payload, "city"),
            _string(payload, "state"),
            _optional_string(payload, "country"),
        )


@dataclass(frozen=True)
class GetOpenOrderInput:
    @classmethod
    def from_payload(cls, payload: Mapping[str, Any]) -> "GetOpenOrderInput":
        _reject_identifiers(payload)
        return cls()


@dataclass(frozen=True)
class AddOrderItemInput:
    service_type: str
    environment: str

    @classmethod
    def from_payload(cls, payload: Mapping[str, Any]) -> "AddOrderItemInput":
        _reject_identifiers(payload)
        return cls(_string(payload, "serviceType"), _string(payload, "environment"))


@dataclass(frozen=True)
class ChangeOrderItemInput:
    item_number: int
    service_type: str | None
    environment: str | None

    @classmethod
    def from_payload(cls, payload: Mapping[str, Any]) -> "ChangeOrderItemInput":
        _reject_identifiers(payload)
        service_type = _optional_string(payload, "serviceType")
        environment = _optional_string(payload, "environment")
        if service_type is None and environment is None:
            raise ValueError("serviceType or environment is required")
        return cls(_integer(payload, "itemNumber"), service_type, environment)


@dataclass(frozen=True)
class RemoveOrderItemInput:
    item_number: int

    @classmethod
    def from_payload(cls, payload: Mapping[str, Any]) -> "RemoveOrderItemInput":
        _reject_identifiers(payload)
        return cls(_integer(payload, "itemNumber"))


@dataclass(frozen=True)
class PrepareOrderPaymentInput:
    method: str

    @classmethod
    def from_payload(cls, payload: Mapping[str, Any]) -> "PrepareOrderPaymentInput":
        _reject_identifiers(payload)
        method = _string(payload, "method").upper()
        if method not in {"PIX", "CARD"}:
            raise ValueError("method must be PIX or CARD")
        return cls(method)


@dataclass(frozen=True)
class OpenMinorConsentInput:
    @classmethod
    def from_payload(cls, payload: Mapping[str, Any]) -> "OpenMinorConsentInput":
        _reject_identifiers(payload)
        return cls()


@dataclass(frozen=True)
class PreparePaymentInput:
    service_type: str
    method: str

    @classmethod
    def from_payload(cls, payload: Mapping[str, Any]) -> "PreparePaymentInput":
        _reject_identifiers(payload)
        return cls(_string(payload, "serviceType"), _string(payload, "method"))


@dataclass(frozen=True)
class RequestHumanHandoffInput:
    reason: str

    @classmethod
    def from_payload(cls, payload: Mapping[str, Any]) -> "RequestHumanHandoffInput":
        _reject_identifiers(payload)
        return cls(_string(payload, "reason"))


def _reject_identifiers(payload: Mapping[str, Any]) -> None:
    forbidden = {"contactId", "turnId", "idempotencyKey", "phoneNumber"}
    supplied = forbidden.intersection(payload.keys())
    if supplied:
        raise ValueError("model identifiers are not accepted: " + ", ".join(sorted(supplied)))
