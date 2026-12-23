# Creates the test key and the release key, then stores both in GitHub Secrets.
# Needs Git for Windows and GitHub CLI (run "gh auth login" once). Android Studio is not needed.
param([string]$Folder = (Join-Path $HOME 'OpenDashCam-keys'))
$ErrorActionPreference = 'Stop'

$openssl = 'usr\bin\openssl.exe', 'mingw64\bin\openssl.exe', 'bin\openssl.exe' |
    ForEach-Object { Join-Path (Split-Path (Split-Path (Get-Command git).Source)) $_ } |
    Where-Object { Test-Path $_ } | Select-Object -First 1
if (-not $openssl) { throw 'openssl.exe was not found. Install Git for Windows.' }
$repo = gh repo view --json nameWithOwner --jq .nameWithOwner
if ($LASTEXITCODE -ne 0) { throw 'Run this from the OpenDashCam folder after "gh auth login".' }
if (Test-Path $Folder) { throw "$Folder already exists. Keys were not replaced, because a new key breaks app updates." }
New-Item -ItemType Directory $Folder | Out-Null

foreach ($kind in 'test', 'release') {
    $password = (& $openssl rand -hex 24).Trim()
    $env:ODC_PASS = $password
    $pem = Join-Path $Folder "$kind.pem"
    $cert = Join-Path $Folder "$kind-cert.pem"
    $p12 = Join-Path $Folder "$kind.p12"
    # openssl prints progress on stderr; that must not stop the script.
    $ErrorActionPreference = 'Continue'
    & $openssl req -x509 -newkey rsa:4096 -sha256 -days 10950 -nodes -keyout $pem -out $cert -subj "/CN=OpenDashCam $kind" 2>$null
    if ($LASTEXITCODE -ne 0) { throw 'Key creation failed.' }
    & $openssl pkcs12 -export -name opendashcam -inkey $pem -in $cert -out $p12 -passout env:ODC_PASS
    if ($LASTEXITCODE -ne 0) { throw 'Keystore creation failed.' }
    $ErrorActionPreference = 'Stop'
    Remove-Item $pem, $cert
    Set-Content (Join-Path $Folder "$kind-password.txt") $password -Encoding ascii

    $name = $kind.ToUpper()
    gh secret set "${name}_KEYSTORE_BASE64" --repo $repo --body ([Convert]::ToBase64String([IO.File]::ReadAllBytes($p12)))
    if ($LASTEXITCODE -ne 0) { throw 'Saving the secret failed.' }
    gh secret set "${name}_KEYSTORE_PASSWORD" --repo $repo --body $password
    if ($LASTEXITCODE -ne 0) { throw 'Saving the secret failed.' }
}
Remove-Item Env:ODC_PASS
Write-Host "Done. Back up $Folder somewhere safe and private. If the release key is lost, the app can never be updated."
