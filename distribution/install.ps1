$ErrorActionPreference = 'Stop'
& python (Join-Path $PSScriptRoot 'aiwde.py') install @args
exit $LASTEXITCODE
