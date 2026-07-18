#!/bin/sh
set -eu

if [ "${WAIT_FOR_MCP:-true}" = "true" ]; then
    mcp_host="${MCP_WAIT_HOST:-127.0.0.1}"
    mcp_port="${MCP_WAIT_PORT:-7788}"
    echo "Waiting for MCP at ${mcp_host}:${mcp_port}..."
    until nc -z "${mcp_host}" "${mcp_port}"; do
        sleep 1
    done
fi

exec java ${JAVA_OPTS:--Xms128m -Xmx256m -XX:+ExitOnOutOfMemoryError} -jar /app/xiaocan.jar
