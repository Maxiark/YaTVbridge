from __future__ import annotations

from typing import Any

import voluptuous as vol

from homeassistant import config_entries
from homeassistant.core import callback
from homeassistant.data_entry_flow import FlowResult
from homeassistant.helpers import aiohttp_client
from homeassistant.helpers.selector import (
    SelectOptionDict,
    SelectSelector,
    SelectSelectorConfig,
    SelectSelectorMode,
)

from .api import TVBridgeClient, TVBridgeError
from .const import (
    CONF_APP_LABELS,
    CONF_CACHED_COMMANDS,
    CONF_IMPORT_COMMANDS,
    CONF_NAME,
    CONF_SELECTED_APPS,
    CONF_TOKEN,
    CONF_URL,
    DEFAULT_NAME,
    DOMAIN,
)


def _normalize_url(raw: str) -> str:
    url = raw.strip().rstrip("/")
    if not url.startswith(("http://", "https://")):
        url = f"http://{url}"
    return url


class TVBridgeConfigFlow(config_entries.ConfigFlow, domain=DOMAIN):
    """Handle a config flow for TVBridge."""

    VERSION = 1

    def __init__(self) -> None:
        self._conn_data: dict[str, Any] = {}
        self._apps: list[dict[str, str]] = []
        self._commands: list[dict[str, str]] = []

    async def async_step_user(self, user_input: dict[str, Any] | None = None) -> FlowResult:
        errors: dict[str, str] = {}

        if user_input is not None:
            url = _normalize_url(user_input[CONF_URL])
            token = user_input.get(CONF_TOKEN, "").strip()
            name = user_input.get(CONF_NAME, DEFAULT_NAME).strip() or DEFAULT_NAME

            session = aiohttp_client.async_get_clientsession(self.hass)
            client = TVBridgeClient(session, url, token)

            try:
                await client.get_status()
                self._apps = await client.get_apps()
                self._commands = await client.get_commands()
            except TVBridgeError as err:
                if "invalid_auth" in str(err):
                    errors["base"] = "invalid_auth"
                else:
                    errors["base"] = "cannot_connect"
            else:
                self._conn_data = {
                    CONF_URL: url,
                    CONF_TOKEN: token,
                    CONF_NAME: name,
                }
                await self.async_set_unique_id(url)
                self._abort_if_unique_id_configured()
                return await self.async_step_apps()

        schema = vol.Schema(
            {
                vol.Required(CONF_URL, default="http://192.168.1.50:8088"): str,
                vol.Optional(CONF_NAME, default=DEFAULT_NAME): str,
                vol.Optional(CONF_TOKEN, default=""): str,
            }
        )
        return self.async_show_form(step_id="user", data_schema=schema, errors=errors)

    async def async_step_apps(self, user_input: dict[str, Any] | None = None) -> FlowResult:
        if user_input is not None:
            selected_pkgs: list[str] = list(user_input.get(CONF_SELECTED_APPS, []))
            app_labels = {
                a["package"]: a["name"]
                for a in self._apps
                if a.get("package") in selected_pkgs
            }
            return self.async_create_entry(
                title=self._conn_data[CONF_NAME],
                data=self._conn_data,
                options={
                    CONF_IMPORT_COMMANDS: bool(user_input.get(CONF_IMPORT_COMMANDS, True)),
                    CONF_SELECTED_APPS: selected_pkgs,
                    CONF_APP_LABELS: app_labels,
                    CONF_CACHED_COMMANDS: self._commands,
                },
            )

        app_options = [
            SelectOptionDict(value=a["package"], label=f"{a['name']} ({a['package']})")
            for a in self._apps
            if a.get("package")
        ]

        schema = vol.Schema(
            {
                vol.Optional(CONF_IMPORT_COMMANDS, default=True): bool,
                vol.Optional(CONF_SELECTED_APPS, default=[]): SelectSelector(
                    SelectSelectorConfig(
                        options=app_options,
                        multiple=True,
                        mode=SelectSelectorMode.DROPDOWN,
                    )
                ),
            }
        )
        return self.async_show_form(step_id="apps", data_schema=schema)

    @staticmethod
    @callback
    def async_get_options_flow(config_entry: config_entries.ConfigEntry) -> config_entries.OptionsFlow:
        return TVBridgeOptionsFlow()


class TVBridgeOptionsFlow(config_entries.OptionsFlow):
    """Handle TVBridge options (re-fetch apps & commands from TV)."""

    async def async_step_init(self, user_input: dict[str, Any] | None = None) -> FlowResult:
        errors: dict[str, str] = {}
        session = aiohttp_client.async_get_clientsession(self.hass)
        client = TVBridgeClient(
            session,
            self.config_entry.data[CONF_URL],
            self.config_entry.data.get(CONF_TOKEN, ""),
        )

        apps: list[dict[str, str]] = []
        commands: list[dict[str, str]] = list(self.config_entry.options.get(CONF_CACHED_COMMANDS, []))
        try:
            apps = await client.get_apps()
            commands = await client.get_commands()
        except TVBridgeError:
            errors["base"] = "cannot_connect"

        current_labels: dict[str, str] = dict(self.config_entry.options.get(CONF_APP_LABELS, {}))
        for a in apps:
            if a.get("package"):
                current_labels[a["package"]] = a.get("name", a["package"])

        if user_input is not None and not errors:
            selected_pkgs: list[str] = list(user_input.get(CONF_SELECTED_APPS, []))
            kept_labels = {pkg: current_labels.get(pkg, pkg) for pkg in selected_pkgs}
            return self.async_create_entry(
                title="",
                data={
                    CONF_IMPORT_COMMANDS: bool(user_input.get(CONF_IMPORT_COMMANDS, True)),
                    CONF_SELECTED_APPS: selected_pkgs,
                    CONF_APP_LABELS: kept_labels,
                    CONF_CACHED_COMMANDS: commands,
                },
            )

        selected_now: list[str] = list(self.config_entry.options.get(CONF_SELECTED_APPS, []))
        # Merge live apps + already-selected packages so nothing disappears if an app was hidden
        seen = set()
        app_options: list[SelectOptionDict] = []
        for a in apps:
            pkg = a.get("package")
            if pkg and pkg not in seen:
                seen.add(pkg)
                app_options.append(SelectOptionDict(value=pkg, label=f"{a['name']} ({pkg})"))
        for pkg in selected_now:
            if pkg not in seen:
                seen.add(pkg)
                app_options.append(SelectOptionDict(value=pkg, label=f"{current_labels.get(pkg, pkg)} ({pkg})"))

        schema = vol.Schema(
            {
                vol.Optional(
                    CONF_IMPORT_COMMANDS,
                    default=self.config_entry.options.get(CONF_IMPORT_COMMANDS, True),
                ): bool,
                vol.Optional(
                    CONF_SELECTED_APPS,
                    default=selected_now,
                ): SelectSelector(
                    SelectSelectorConfig(
                        options=app_options,
                        multiple=True,
                        mode=SelectSelectorMode.DROPDOWN,
                    )
                ),
            }
        )
        return self.async_show_form(step_id="init", data_schema=schema, errors=errors)
