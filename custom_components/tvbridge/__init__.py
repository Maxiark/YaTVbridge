from __future__ import annotations

import logging
from typing import Any

import voluptuous as vol

from homeassistant.config_entries import ConfigEntry
from homeassistant.core import HomeAssistant, ServiceCall
from homeassistant.helpers import aiohttp_client

from .api import TVBridgeClient, TVBridgeError
from .const import (
    CONF_CACHED_COMMANDS,
    CONF_IMPORT_COMMANDS,
    CONF_NAME,
    CONF_TOKEN,
    CONF_URL,
    DEFAULT_NAME,
    DOMAIN,
    PLATFORMS,
)

_LOGGER = logging.getLogger(__name__)

SERVICE_LAUNCH_APP = "launch_app"
SERVICE_LAUNCH_SCHEMA = vol.Schema(
    {
        vol.Required("package"): str,
        vol.Optional("entry_id"): str,
    }
)


async def async_setup_entry(hass: HomeAssistant, entry: ConfigEntry) -> bool:
    """Set up TVBridge from a config entry."""
    session = aiohttp_client.async_get_clientsession(hass)
    client = TVBridgeClient(
        session=session,
        base_url=entry.data[CONF_URL],
        token=entry.data.get(CONF_TOKEN, ""),
    )

    # Fetch live commands from TVBridge if TV is online; fall back to cached commands if TV is off
    commands: list[dict[str, str]] = list(entry.options.get(CONF_CACHED_COMMANDS, []))
    if entry.options.get(CONF_IMPORT_COMMANDS, True):
        try:
            fresh = await client.get_commands()
            commands = fresh
            if fresh != entry.options.get(CONF_CACHED_COMMANDS):
                new_opts = dict(entry.options)
                new_opts[CONF_CACHED_COMMANDS] = fresh
                hass.config_entries.async_update_entry(entry, options=new_opts)
        except TVBridgeError as err:
            _LOGGER.warning("TVBridge offline during setup (%s), using cached commands", err)

    hass.data.setdefault(DOMAIN, {})
    hass.data[DOMAIN][entry.entry_id] = {
        "client": client,
        "commands": commands,
        "name": entry.data.get(CONF_NAME, DEFAULT_NAME),
    }

    await hass.config_entries.async_forward_entry_setups(entry, PLATFORMS)
    entry.async_on_unload(entry.add_update_listener(_async_update_listener))

    if not hass.services.has_service(DOMAIN, SERVICE_LAUNCH_APP):
        async def _handle_launch_app(call: ServiceCall) -> None:
            pkg = call.data["package"]
            target_id = call.data.get("entry_id")
            entries: dict[str, Any] = hass.data.get(DOMAIN, {})
            if target_id and target_id in entries:
                await entries[target_id]["client"].launch_app(pkg)
            else:
                for item in entries.values():
                    await item["client"].launch_app(pkg)
                    break

        hass.services.async_register(
            DOMAIN,
            SERVICE_LAUNCH_APP,
            _handle_launch_app,
            schema=SERVICE_LAUNCH_SCHEMA,
        )

    return True


async def _async_update_listener(hass: HomeAssistant, entry: ConfigEntry) -> None:
    """Reload entry when options change."""
    await hass.config_entries.async_reload(entry.entry_id)


async def async_unload_entry(hass: HomeAssistant, entry: ConfigEntry) -> bool:
    """Unload a config entry."""
    unload_ok = await hass.config_entries.async_unload_platforms(entry, PLATFORMS)
    if unload_ok:
        hass.data.get(DOMAIN, {}).pop(entry.entry_id, None)
    return unload_ok
