# Sets up the Skye window's token once, so nothing is pasted (2026-11-04). It mints a token inside
# the server container, which only someone with Docker on the Dell can do, and opens /skye with it in
# the address's fragment, which never reaches the server; the page keeps it and clears the address.
# Run again only if the window ever asks for a token (the token's expiry, or Brave's data cleared).
$brave = "$env:ProgramFiles\BraveSoftware\Brave-Browser\Application\brave.exe"
if (-not (Test-Path $brave)) { throw "Brave not found at $brave" }
$token = (docker exec docker-server-1 uv run --no-sync python -m scripts.mint_token | Select-Object -Last 1).Trim()
if (-not $token) { throw "No token: is the server container up?" }
Start-Process $brave "--app=http://localhost:8000/skye#token=$token --window-size=1280,860"
