# Shared by the build and by independent verification of a downloaded release.
# The thumbprint selects a certificate. SHA-256 is used for both signed digests.
function Get-SitrSignTool {
    $kits = Join-Path ([Environment]::GetFolderPath('ProgramFilesX86')) 'Windows Kits\10\bin'
    $sdk = Get-ChildItem -LiteralPath $kits -Directory -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -match '^\d+\.\d+\.\d+\.\d+$' } |
        Sort-Object { [version]$_.Name } -Descending
    $paths = @(foreach ($kit in $sdk) { Join-Path $kit.FullName 'x64\signtool.exe' })
    $paths += Join-Path $env:USERPROFILE '.nuget\packages\.sitr-signtool\10.0.28000.3231\x64\signtool.exe'
    $paths += @(Get-Command signtool.exe -CommandType Application -ErrorAction SilentlyContinue |
        Select-Object -ExpandProperty Source)
    foreach ($path in $paths) {
        if (!(Test-Path -LiteralPath $path -PathType Leaf)) { continue }
        $dir = Split-Path -Parent $path
        foreach ($name in 'signtool.exe','mssign32.dll','wintrust.dll') {
            $component = Join-Path $dir $name
            if ($name -ne 'signtool.exe' -and !(Test-Path -LiteralPath $component -PathType Leaf)) { continue }
            $auth = Get-AuthenticodeSignature -LiteralPath $component
            if ($auth.Status -ne 'Valid' -or $auth.SignerCertificate.Subject -notmatch '(^|, )O=Microsoft Corporation(,|$)' -or
                (Get-Item -LiteralPath $component).VersionInfo.OriginalFilename -ine $name) {
                throw "Microsoft SignTool component verification failed: $name."
            }
        }
        return $path
    }
    throw 'Install Microsoft SignTool from the Windows SDK on the signing machine.'
}

function Assert-SitrPublisherId([string]$Thumbprint) {
    if ($Thumbprint -notmatch '\A[0-9a-fA-F]{40}\z') {
        throw 'Set SITR_WINDOWS_CERT_THUMBPRINT to the 40 hex digits of the Windows publisher certificate.'
    }
}

function Get-SitrSigningToolForPublisher([string]$Thumbprint) {
    Assert-SitrPublisherId $Thumbprint
    $selected = Get-ChildItem -LiteralPath Cert:\CurrentUser\My -CodeSigningCert |
        Where-Object { $_.Thumbprint -eq $Thumbprint -and $_.HasPrivateKey }
    if (!$selected -or $selected.Subject -eq $selected.Issuer -or !$selected.Verify()) {
        throw 'A trusted code signing certificate with a private key in CurrentUser\My is required.'
    }
    Get-SitrSignTool
}

function Assert-SitrWindowsSignature([string]$File, [string]$Thumbprint, [string]$SignTool) {
    Assert-SitrPublisherId $Thumbprint
    $auth = Get-AuthenticodeSignature -LiteralPath $File
    if ($auth.Status -ne 'Valid' -or $auth.SignatureType -ne 'Authenticode' -or
        $auth.SignerCertificate.Thumbprint -ne $Thumbprint -or
        $auth.SignerCertificate.Subject -eq $auth.SignerCertificate.Issuer -or !$auth.TimeStamperCertificate) {
        throw "Missing or invalid Windows publisher signature or timestamp on $([IO.Path]::GetFileName($File))."
    }
    # /pa checks Authenticode policy, /all checks every signature. Reject warnings too.
    & $SignTool verify /q /pa /all /tw $File
    if ($LASTEXITCODE -ne 0) { throw 'SignTool publisher or timestamp verification failed.' }
}

function Protect-SitrWindowsBinary([string]$File, [string]$Thumbprint, [string]$SignTool) {
    Assert-SitrPublisherId $Thumbprint
    & $SignTool sign /sha1 $Thumbprint /fd SHA256 /tr http://timestamp.digicert.com /td SHA256 $File
    if ($LASTEXITCODE -ne 0) { throw 'Windows signing or timestamping failed.' }
    Assert-SitrWindowsSignature $File $Thumbprint $SignTool
}

function Assert-SitrDnsSignature([IO.Stream]$Resource, [string]$Thumbprint, [string]$SignTool) {
    if (!$Resource) { throw 'Missing embedded DNS service.' }
    # WinVerifyTrust needs a real PE path. Keep it read-only throughout verification.
    $path = Join-Path ([IO.Path]::GetTempPath()) ("sitr-verify-" + [guid]::NewGuid().ToString('N') + '.exe')
    $stream = [IO.File]::Open($path, 'CreateNew', 'Write', 'None')
    try {
        try { $Resource.CopyTo($stream) } finally { $stream.Dispose() }
        $read = [IO.File]::Open($path, 'Open', 'Read', 'Read')
        try {
            $Resource.Position = 0
            if ((Get-FileHash -InputStream $Resource).Hash -ne (Get-FileHash -InputStream $read).Hash) {
                throw 'Temporary service differs from the embedded binary.'
            }
            Assert-SitrWindowsSignature $path $Thumbprint $SignTool
        } finally { $read.Dispose() }
    } finally { [IO.File]::Delete($path) }
}
