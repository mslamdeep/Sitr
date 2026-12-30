param(
    [string]$OutputFile, [switch]$Test, [switch]$SyncDesktop,
    [switch]$RequireWindowsSignature, [switch]$CheckOnly,
    [string]$BuildToolsVersion
)
$ErrorActionPreference='Stop'
$root=Split-Path -Parent $PSScriptRoot
$sourceDir=Join-Path $PSScriptRoot 'src'
$localDir=Join-Path $root 'local'
if (Test-Path -LiteralPath $localDir) {
    $folder=Get-Item -LiteralPath $localDir -Force
    if (!$folder.PSIsContainer -or ($folder.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        throw 'Expected a local project directory without redirection.'
    }
}
. (Join-Path $PSScriptRoot 'WindowsSigning.ps1')
$publisher=$env:SITR_WINDOWS_CERT_THUMBPRINT
if ($RequireWindowsSignature -or $publisher) {
    # Fail before compiling, touching the catalogue, or replacing any release.
    $signTool=Get-SitrSigningToolForPublisher $publisher
    $Test=$true
} else {
    Write-Warning 'Unsigned Windows build. No publisher certificate configured.'
}
if ($CheckOnly) {
    if ($OutputFile -or $SyncDesktop) { throw 'CheckOnly cannot publish output files.' }
    $Test=$true
}
$apk=Join-Path $root 'app\build\outputs\apk\release\app-release.apk'
$catalog=Join-Path $PSScriptRoot 'releases.csv'
# Prefer the preserved signed APK after a clean. Older checkouts used the project root.
if (!(Test-Path -LiteralPath $apk -PathType Leaf)) {
    $published=Get-Content -LiteralPath $catalog -Tail 1
    if ($published -cnotmatch '^[1-9][0-9]*,([0-9]+\.[0-9]+\.[0-9]+),([0-9A-F]{64})$') {throw 'Invalid release history.'}
    $filename="Sitr-$($Matches[1])-release.apk"
    $apk=Join-Path $localDir $filename
    if (!(Test-Path -LiteralPath $apk)) { $apk=Join-Path $root $filename }
    if ((Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash -cne $Matches[2]) {throw 'Published APK mismatch.'}
}
$certificate='05377d48040a5310cedb7809524579f13f014f27f2e0108d66fec574ce51de18'
$sdk=$env:ANDROID_HOME
if(!$sdk){$sdk=$env:ANDROID_SDK_ROOT}
if(!$sdk){$sdk=Join-Path $env:LOCALAPPDATA 'Android\Sdk'}
$tools=Get-ChildItem -LiteralPath (Join-Path $sdk 'build-tools') -Directory |
    Where-Object { $_.Name -match '^\d+\.\d+\.\d+$' -and
        (!$BuildToolsVersion -or $_.Name -eq $BuildToolsVersion) -and
        (Test-Path -LiteralPath (Join-Path $_.FullName 'apksigner.bat')) -and
        (Test-Path -LiteralPath (Join-Path $_.FullName 'aapt.exe')) } |
    Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1
if(!$tools){throw 'Install Android SDK Build Tools to verify the signed APK.'}
Write-Output "Verifying Android release with Build Tools $($tools.Name)"

# Use the verified manifest, never an APK filename or a modification date.
$payload=[IO.File]::Open($apk,'Open','Read','Read')
try {
$proof=& (Join-Path $tools.FullName 'apksigner.bat') verify --verbose --print-certs $apk
if($LASTEXITCODE -ne 0){throw "Android apksigner verification failed with exit code $LASTEXITCODE."}
if(!($proof -match '^Verified using v[23] scheme .*: true$')){throw 'APK Signature Scheme v2 or v3 required.'}
if(!($proof -match '^Number of signers: 1$')){throw 'Exactly one Android release signer required.'}
if(!($proof -match "^Signer #1 certificate SHA-256 digest: $certificate$")){
    throw 'The release must be signed by the original Sitr Android certificate.'
}
# Windows aapt cannot decode an absolute path containing Arabic characters.
Push-Location -LiteralPath (Split-Path -Parent $apk)
try {
    $badging=& (Join-Path $tools.FullName 'aapt.exe') dump badging (Split-Path -Leaf $apk)
} finally { Pop-Location }
if($LASTEXITCODE -ne 0 -or ($badging -match '^application-debuggable') -or
   $badging[0] -notmatch "^package: name='app\.sitr\.local' versionCode='([1-9][0-9]*)' versionName='([0-9]+\.[0-9]+\.[0-9]+)'"){
    throw 'Unexpected application id, version or debuggable APK.'
}
$code=[int]$Matches[1]
$version=$Matches[2]
$hash=(Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash
$history=[IO.File]::ReadAllText($catalog).TrimEnd()
$last=0
foreach($line in ($history -split '\r?\n')){
    if($line -cnotmatch '^([1-9][0-9]*),([0-9]+\.[0-9]+\.[0-9]+),([0-9A-F]{64})$' -or [int]$Matches[1] -le $last){
        throw 'Invalid release history.'
    }
    $last=[int]$Matches[1]
    $lastName=$Matches[2]
    $lastHash=$Matches[3]
}
if($code -lt $last -or ($code -eq $last -and ($hash -ne $lastHash -or $version -ne $lastName))){
    throw 'Refusing to downgrade or reuse a released versionCode. Increment the Android release version.'
}
if($code -gt $last){
    if ($CheckOnly) {throw 'CheckOnly requires an APK already in releases.csv.'}
    if([version]$version -le [version]$lastName){throw 'Increment Android versionName for the new public release.'}
    $entry="$code,$version,$hash"
    [IO.File]::WriteAllText($catalog,($history+[Environment]::NewLine+$entry+[Environment]::NewLine),[Text.Encoding]::ASCII)
}
Write-Output "Verified app.sitr.local $version ($code)"
# Compile the DNS service's VERSIONINFO before signing it.
function New-SitrVersionObject([string]$BasePath,[string]$Version) {
    # The Android NDK already ships LLVM's COFF resource compiler.
    $relative='toolchains\llvm\prebuilt\windows-x86_64\bin\llvm-windres.exe'
    $roots=@($env:ANDROID_NDK_HOME,(Join-Path $sdk 'ndk\28.2.13676358'))
    $roots+=@(Get-ChildItem -LiteralPath (Join-Path $sdk 'ndk') -Directory -ErrorAction SilentlyContinue |
        Sort-Object Name -Descending | Select-Object -ExpandProperty FullName)
    $tool=$roots | Where-Object { $_ } | ForEach-Object { Join-Path $_ $relative } |
        Where-Object { Test-Path -LiteralPath $_ -PathType Leaf } | Select-Object -First 1
    if(!$tool){$tool=(Get-Command llvm-windres.exe -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1).Source}
    if(!$tool){throw 'Install Android NDK r28c or provide llvm-windres.exe on PATH.'}
    $source=[IO.File]::ReadAllText((Join-Path $PSScriptRoot 'resolver\version.rc'))
    $source=$source.Replace('SITR_VERSION_STRING',$Version).Replace('SITR_VERSION_NUMBERS',$Version.Replace('.',','))
    [IO.File]::WriteAllText("$BasePath.rc",$source,[Text.Encoding]::ASCII)
    & $tool --target=pe-x86-64 --input-format=rc --output-format=coff "$BasePath.rc" "$BasePath.syso"
    if($LASTEXITCODE -ne 0) {throw 'DNS version resource compilation failed.'}
}
function Assert-SitrVersion([string]$Path,[string]$Version,[string]$Filename) {
    $meta=[Diagnostics.FileVersionInfo]::GetVersionInfo($Path)
    if ($meta.ProductName -cne 'Sitr' -or $meta.ProductVersion -cne $Version -or
        $meta.FileVersion -cne $Version -or $meta.OriginalFilename -cne $Filename) {
        throw "Incorrect Windows product metadata on $Filename."
    }
}
$assistantSource=[IO.File]::ReadAllText((Join-Path $sourceDir 'ui\Assistant.cs'))
if ($assistantSource -cnotmatch 'AssemblyVersion\("(\d+\.\d+\.\d+\.\d+)"\)') {throw 'Missing Windows version.'}
$windowsVersion=$Matches[1]
# Keep the service byte-identical for assistant-only upgrades. Take its own
# version from the filter generation used by the installed-service check.
$controller=[IO.File]::ReadAllText((Join-Path $sourceDir 'pc\PcController.cs'))
if ($controller -cnotmatch 'FirstResolver\s*=\s*new Version\(([\d, ]+)\)') {throw 'Missing resolver version.'}
$resolverVersion=($Matches[1] -replace ' ','').Replace(',','.')
if ($resolverVersion -notmatch '^\d+\.\d+\.\d+\.\d+$' -or [version]$resolverVersion -gt [version]$windowsVersion) {throw 'Invalid resolver version.'}
$dictionary=[IO.Path]::GetTempFileName()
$resolver=Join-Path ([IO.Path]::GetTempPath()) ("sitr-dns-"+[guid]::NewGuid().ToString('N')+".exe")
try {
    # Read the same literal lists used by the signed Android build. Do not export the help exceptions.
    $source=[IO.File]::ReadAllText((Join-Path $root 'app\src\main\java\app\sitr\local\SearchTerms.java'))
    $phrases=foreach($list in 'PHRASES','EXACT'){
        $body=[regex]::Match($source,('(?s)\b'+$list+'\s*=\s*Collections\.unmodifiableList\(Arrays\.asList\((.*?)\)\);'))
        if(!$body.Success){throw 'Missing Android dictionary'}
        foreach($term in [regex]::Matches(($body.Groups[1].Value -replace '(?m)//.*$',''),'"([^"\\\r\n]+)"')){$term.Groups[1].Value}
    }
    if($phrases.Count -ne 320){throw 'Verify the shared search dictionary and browser rule limits.'}
    # Additional caption matchers have no effect on the stable numbering of browser policies.
    $photo=foreach($name in 'PHOTO_EXACT','PHOTO_PHRASES','PHOTO_CONTEXT','PHOTO_NEUTRAL'){
        $section=[regex]::Match($source,('(?s)\b'+$name+'\s*=\s*\{(.*?)\};'))
        if(!$section.Success){throw 'Missing image search vocabulary'}
        '@'+$name
        if($name -eq 'PHOTO_EXACT'){
            $hot=[regex]::Match($source,'\bHOT_QUERY\s*=\s*"([^"]+)"')
            if(!$hot.Success -or $hot.Groups[1].Value -cne 'hot'){throw 'Unrecognized standalone image search term'}
            $hot.Groups[1].Value
        }
        foreach($literal in [regex]::Matches($section.Groups[1].Value,'"([^"\\\r\n]+)"')){$literal.Groups[1].Value}
    }
    [IO.File]::WriteAllLines($dictionary,[string[]]($phrases+$photo),[Text.UTF8Encoding]::new($false))
    $go=Join-Path $env:USERPROFILE 'go\pkg\mod\golang.org\toolchain@v0.0.1-go1.27.5.windows-amd64\bin\go.exe'
    if(!(Test-Path -LiteralPath $go)){$go=(Get-Command go.exe -CommandType Application).Source}
    $oldGo=@{}
    Push-Location -LiteralPath (Join-Path $PSScriptRoot 'resolver')
    try {
        $options=@{CGO_ENABLED='0';GOOS='windows';GOARCH='amd64';GOWORK='off';GO111MODULE='off';GOPROXY='off';GOFLAGS=''}
        foreach($name in $options.Keys) {
            $oldGo[$name]=[Environment]::GetEnvironmentVariable($name)
            [Environment]::SetEnvironmentVariable($name,$options[$name])
        }
        if($Test){
            # Go 1.25/1.26 default to legacy timers outside modules. synctest requires synchronous timers.
            $previousDebug=$env:GODEBUG
            try {
                $env:GODEBUG='asynctimerchan=0'
                & $go test -count=1 .
            } finally { $env:GODEBUG=$previousDebug }
            if($LASTEXITCODE -ne 0){throw 'Windows DNS tests failed'}
        }
        New-SitrVersionObject $resolver $resolverVersion
        # Go's pack step opens .syso objects on disk even when an overlay is set.
        $versionObject=Join-Path $PSScriptRoot 'resolver\version_windows_amd64.syso'
        [IO.File]::Copy("$resolver.syso",$versionObject,$false)
        try {
            & $go build -trimpath -buildvcs=false -ldflags '-s -w' -o $resolver .
            if($LASTEXITCODE -ne 0){throw 'Windows DNS service compilation failed'}
        } finally { [IO.File]::Delete($versionObject) }
        Assert-SitrVersion $resolver $resolverVersion 'SitrFamilyDNS.exe'
        if ($publisher) { Protect-SitrWindowsBinary $resolver $publisher $signTool }
    } finally {
        foreach($name in $oldGo.Keys){[Environment]::SetEnvironmentVariable($name,$oldGo[$name])}
        Pop-Location
    }
# The SDK is a build dependency. Keep its pinned Microsoft NuGet package in a
# separate cache, never beside the assistant. The installed Runtime stays evergreen.
function Get-SitrWebViewSdk {
    $id='microsoft.web.webview2'
    $version='1.0.4443.33'
    $sha512='iNDOkbiSHNefKVZGSZcs6gMuyCIAd874TL/OIjkQV0Bh40VZDe08eBF/DNA1DAWnvnQqpVyHbj2LGdP4NKpwOQ=='
    $cache=Join-Path $env:USERPROFILE ".nuget\packages\.sitr-webview2\$version"
    $package=Join-Path $cache "$id.$version.nupkg"
    $cached=[IO.File]::Exists($package)
    if($cached){$bytes=[IO.File]::ReadAllBytes($package)}
    else {
        $client=[Net.WebClient]::new()
        try {$bytes=$client.DownloadData("https://api.nuget.org/v3-flatcontainer/$id/$version/$id.$version.nupkg")}
        finally {$client.Dispose()}
    }
    $algorithm=[Security.Cryptography.SHA512]::Create()
    try {
        if([Convert]::ToBase64String($algorithm.ComputeHash($bytes)) -cne $sha512){throw 'WebView2 SDK digest mismatch.'}
        if(!$cached){
            [void][IO.Directory]::CreateDirectory($cache)
            [IO.File]::WriteAllBytes($package,$bytes)
        }
        $entries=@{'Core'='lib/net462/Microsoft.Web.WebView2.Core.dll'; 'Wpf'='lib/net462/Microsoft.Web.WebView2.Wpf.dll'}
        foreach($arch in 'x86','x64','arm64'){$entries[$arch]="runtimes/win-$arch/native/WebView2Loader.dll"}
        $sdk=@{}
        $archive=[IO.Compression.ZipArchive]::new([IO.MemoryStream]::new($bytes),'Read')
        try {
            foreach($part in $entries.Keys){
                $path=Join-Path $cache ($part+'.dll')
                $inputStream=$archive.GetEntry($entries[$part]).Open()
                try {
                    if(![IO.File]::Exists($path)){
                        $outStream=[IO.File]::Open($path,'CreateNew','Write','None')
                        try {$inputStream.CopyTo($outStream)} finally {$outStream.Dispose()}
                    } elseif((Get-FileHash -InputStream $inputStream).Hash -cne (Get-FileHash -LiteralPath $path).Hash){
                        throw 'Cached WebView2 SDK file mismatch.'
                    }
                } finally {$inputStream.Dispose()}
                $sdk[$part]=$path
            }
        } finally {$archive.Dispose()}
        return $sdk
    } finally {$algorithm.Dispose()}
}
$sourceNames=@(
    'ui\Assistant.cs','ui\Layout.cs','ui\I18n.cs','ui\DesktopText.cs'
    'phone\FollowUp.cs','phone\GoogleTools.cs','phone\Activation.cs','phone\AndroidFacts.cs'
    'phone\Smart.cs','phone\Wireless.cs','phone\WifiPicker.cs','phone\PairingQr.cs','phone\SettingsLinks.cs'
    'pc\PcBrowser.cs','pc\PcSettings.cs','pc\PcNetwork.cs','pc\PcService.cs'
    'pc\PcController.cs','pc\PcPage.cs','pc\PcImages.cs','pc\PcImageResults.cs'
)
$files=@($sourceNames | ForEach-Object { Join-Path $sourceDir $_ })
Add-Type -AssemblyName PresentationFramework,PresentationCore,WindowsBase,System.Xaml,System.IO.Compression
function Get-SitrFrameworkRefs {
    # Compile against the Windows 10 API surface, even on machines with .NET 4.8.1.
    $id='microsoft.netframework.referenceassemblies.net48'
    $version='1.0.3'
    $cache=Join-Path $env:USERPROFILE ".nuget\packages\.sitr-net48\$version"
    [void][IO.Directory]::CreateDirectory($cache)
    $package=Join-Path $cache "$id.$version.nupkg"
    if(Test-Path -LiteralPath $package) { $bytes=[IO.File]::ReadAllBytes($package) }
    else {
        $client=[Net.WebClient]::new()
        try { $bytes=$client.DownloadData("https://api.nuget.org/v3-flatcontainer/$id/$version/$id.$version.nupkg") }
        finally { $client.Dispose() }
    }
    $sum=(Get-FileHash -InputStream ([IO.MemoryStream]::new($bytes)) -Algorithm SHA256).Hash
    if($sum -ne '8a7e348538e7eb91351696911689f49e3d4f63f8bab517432bbe159b8b1104a2'){ throw 'Invalid .NET 4.8 reference package.' }
    if(!(Test-Path -LiteralPath $package)){[IO.File]::WriteAllBytes($package,$bytes)}
    $zip=[IO.Compression.ZipArchive]::new([IO.MemoryStream]::new($bytes),'Read')
    try {
        foreach ($name in 'mscorlib','System','System.Core','System.Xaml','WindowsBase','PresentationCore','PresentationFramework','System.IO.Compression','System.ServiceProcess','System.Xml','System.Drawing') {
            $path=Join-Path $cache "$name.dll"
            $entry=$zip.GetEntry("build/.NETFramework/v4.8/$name.dll").Open()
            try {
                if (![IO.File]::Exists($path)) {
                    $output=[IO.File]::Open($path,'CreateNew','Write','None')
                    try { $entry.CopyTo($output) } finally { $output.Dispose() }
                } elseif((Get-FileHash -InputStream $entry).Hash -ne (Get-FileHash -LiteralPath $path).Hash) {
                    throw "Cached reference mismatch for $name."
                }
            } finally { $entry.Dispose() }
            $path
        }
    } finally { $zip.Dispose() }
}
function Get-SitrWebViewSetup {
    # Microsoft permits bundling the Evergreen bootstrapper. The image gallery
    # can offer it on machines missing the runtime without requiring IT tools.
    $cache=Join-Path $env:USERPROFILE '.nuget\packages\.sitr-webview2\evergreen'
    [void][IO.Directory]::CreateDirectory($cache)
    $setup=Join-Path $cache 'MicrosoftEdgeWebview2Setup.exe'
    $sha='63E5BF691A7EF836950A28AB98DCA63A0572BDADABE15A69588E61CF7F1812A1'
    if(!(Test-Path -LiteralPath $setup)) {
        $client=[Net.WebClient]::new()
        try { $bytes=$client.DownloadData('https://msedge.sf.dl.delivery.mp.microsoft.com/filestreamingservice/files/63f5c9e2-3ccf-47c3-88cc-36a62477a1c5/MicrosoftEdgeWebview2Setup.exe') }
        finally { $client.Dispose() }
        if((Get-FileHash -InputStream ([IO.MemoryStream]::new($bytes))).Hash -ne $sha){throw 'Unexpected WebView2 setup digest.'}
        [IO.File]::WriteAllBytes($setup,$bytes)
    }
    $signature=Get-AuthenticodeSignature -LiteralPath $setup
    if ((Get-FileHash -LiteralPath $setup).Hash -ne $sha -or $signature.Status -ne 'Valid' -or
         $signature.SignerCertificate.Subject -notmatch 'O=Microsoft Corporation(,|$)') {
        throw 'WebView2 installer signature verification failed.'
    }
    return $setup
}
$webSdk=Get-SitrWebViewSdk
$webSdk.Setup=Get-SitrWebViewSetup
$webResources=foreach($part in $webSdk.Keys){"/resource:$($webSdk[$part]),Sitr.Web.$part"}
$sourceRules=Join-Path $PSScriptRoot 'resolver\lists\vision\suggestive.hosts'
$webResources+="/resource:$sourceRules,Sitr.sites"
$wordmark=Join-Path $root 'site\wordmark.png'
$webResources+="/resource:$wordmark,Sitr.wordmark"
$lib=@(Get-SitrFrameworkRefs)
$lib+=@($webSdk.Core,$webSdk.Wpf)
if ($Test) {
    $testDir=Join-Path $PSScriptRoot 'tests'
    $suites='AndroidFactsTests','ActivationTests','WirelessTests','PcBrowserTests','PcNetworkTests','PcControllerTests','PcImageResultsTests'
    $testInputs=$files+@($suites | ForEach-Object { Join-Path $testDir "$_.cs" })
    $cp=New-Object System.CodeDom.Compiler.CompilerParameters
    $cp.GenerateInMemory=$true
    $cp.CompilerOptions='/nostdlib+ /codepage:65001 /resource:"'+$apk+'",Sitr.apk /resource:"'+$catalog+'",Sitr.releases /resource:"'+$dictionary+'",Sitr.terms /resource:"'+$resolver+'",Sitr.dns'
    $cp.CompilerOptions+=' /resource:"'+$sourceRules+'",Sitr.sites'
    $cp.CompilerOptions+=' /resource:"'+$wordmark+'",Sitr.wordmark'
    foreach($part in $webSdk.Keys){$cp.CompilerOptions+=' /resource:"'+$webSdk[$part]+'",Sitr.Web.'+$part}
    foreach($ref in $lib){[void]$cp.ReferencedAssemblies.Add($ref)}
    $compiler=New-Object Microsoft.CSharp.CSharpCodeProvider
    $ut=$compiler.CompileAssemblyFromFile($cp,[string[]]$testInputs)
    if ($ut.Errors.HasErrors) { $ut.Errors | ForEach-Object { $_.ToString() };throw "Test compilation failed" }
    # Tests also assert the original Arabic copy. Never write the user's preference.
    [void]$ut.CompiledAssembly.GetType('Sitr.Activation.I18n').GetMethod('Select',[Reflection.BindingFlags]'Static,NonPublic').Invoke($null,@('ar',$false))
    foreach($suite in $suites){
        $ut.CompiledAssembly.GetType("Sitr.Activation.$suite").GetMethod('Run',[Reflection.BindingFlags]'Static,NonPublic').Invoke($null,$null)
        Write-Output "$suite passed"
    }
}
$assistant=Join-Path $localDir 'Sitr-Activator.exe'
if(!$OutputFile){$OutputFile=$assistant;$SyncDesktop=!$CheckOnly}
$OutputFile=[IO.Path]::GetFullPath($OutputFile)
if([IO.Path]::GetExtension($OutputFile) -ine '.exe'){throw 'An .exe output path is required.'}
if (!$CheckOnly) { [void][IO.Directory]::CreateDirectory((Split-Path -Parent $OutputFile)) }
if ($SyncDesktop -and $OutputFile -ne $assistant) { [void][IO.Directory]::CreateDirectory($localDir) }
$targets=@()
if (!$CheckOnly) { $targets+=$OutputFile }
# Keep both user-facing files in the same folder, even on future signed builds.
if($SyncDesktop -and $OutputFile -ne $assistant){$targets+=$assistant}
if($assistant -in $targets -and (Test-Path -LiteralPath $assistant)){
    $existing=Get-Item -LiteralPath $assistant
    if(($existing.VersionInfo.ProductName -ne 'Sitr Activator' -and
        !($existing.VersionInfo.ProductName -eq 'Sitr' -and $existing.VersionInfo.OriginalFilename -eq 'Sitr-Activator.exe')) -or
        ($existing.Attributes -band [IO.FileAttributes]::ReparsePoint)){
        throw 'Project target is not a regular Sitr Activator executable.'
    }
}
$release=Join-Path $localDir "Sitr-$version-release.apk"
if($SyncDesktop -and (Test-Path -LiteralPath $release)){
    if(((Get-Item -LiteralPath $release).Attributes -band [IO.FileAttributes]::ReparsePoint) -or
       (Get-FileHash -LiteralPath $release -Algorithm SHA256).Hash -ne $hash){
        throw 'Refusing to replace an existing APK with a different build.'
    }
}
foreach($item in @(Get-Process -Name Sitr-Activator -ErrorAction SilentlyContinue)){
    if($item.Path -in $targets){throw 'Close the running Sitr Activator and rebuild to refresh its embedded Android app.'}
}
$stageParent=if ($CheckOnly) { [IO.Path]::GetTempPath() } else { Split-Path -Parent $OutputFile }
$buildDir=Join-Path $stageParent ("sitr-compile-"+[guid]::NewGuid().ToString('N'))
$stage=Join-Path $buildDir 'Sitr-Activator.exe'
$icon=Join-Path ([IO.Path]::GetTempPath()) ("sitr-icon-"+[guid]::NewGuid().ToString('N')+".ico")
try {
    [void][IO.Directory]::CreateDirectory($buildDir)
    # Derive every ICO frame from the same transparent shield used on the site.
    $markStream=[IO.File]::OpenRead((Join-Path $root 'site\mark.png'))
    try {
        $shield=[Windows.Media.Imaging.PngBitmapDecoder]::new($markStream,'PreservePixelFormat','OnLoad').Frames[0]
    } finally { $markStream.Dispose() }
    if($shield.PixelWidth -ne $shield.PixelHeight -or $shield.PixelWidth -lt 256) {
        throw 'Sitr needs a square shield image of at least 256 pixels.'
    }
    # Explorer, high-DPI taskbars and Alt+Tab all request different sizes.
    $sizes=@(16,20,24,32,40,48,64,96,128,256)
    $frames=@{}
    foreach($size in $sizes) {
        $v=[Windows.Media.DrawingVisual]::new()
        [Windows.Media.RenderOptions]::SetBitmapScalingMode($v,'HighQuality')
        $dc=$v.RenderOpen()
        try { $dc.DrawImage($shield,[Windows.Rect]::new(0,0,$size,$size)) }
        finally { $dc.Close() }
        $image=[Windows.Media.Imaging.RenderTargetBitmap]::new($size,$size,96,96,[Windows.Media.PixelFormats]::Pbgra32)
        $image.Render($v)
        $stream=[IO.MemoryStream]::new()
        try {
            $png=[Windows.Media.Imaging.PngBitmapEncoder]::new()
            $png.Frames.Add([Windows.Media.Imaging.BitmapFrame]::Create($image))
            $png.Save($stream)
            $frames[$size]=$stream.ToArray()
        } finally { $stream.Dispose() }
    }
    $writer=[IO.BinaryWriter]::new([IO.File]::Open($icon,[IO.FileMode]::CreateNew))
    try{
        $writer.Write([byte[]](0,0,1,0,$sizes.Count,0))
        $offset=6+16*$sizes.Count
        foreach($size in $sizes){
            $side=$size % 256
            $writer.Write([byte[]]($side,$side,0,0,1,0,32,0))
            $writer.Write([int]$frames[$size].Length)
            $writer.Write([int]$offset)
            $offset+=$frames[$size].Length
        }
        foreach($size in $sizes){ $writer.Write([byte[]]$frames[$size]) }
    }finally{$writer.Dispose()}
    $refs=$lib | ForEach-Object {"/reference:$_"}
    $manifest=Join-Path $PSScriptRoot 'activator.manifest'
    & "$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319\csc.exe" /nologo /noconfig /nostdlib+ /target:winexe /codepage:65001 /optimize+ /platform:anycpu "/win32manifest:$manifest" "/win32icon:$icon" "/resource:$icon,Sitr.icon" "/resource:$apk,Sitr.apk" "/resource:$catalog,Sitr.releases" "/resource:$dictionary,Sitr.terms" "/resource:$resolver,Sitr.dns" "/out:$stage" @webResources @refs @files
    if ($LASTEXITCODE -ne 0){throw 'Windows build failed'}
    Assert-SitrVersion $stage $windowsVersion 'Sitr-Activator.exe'
    Write-Output "Validated Sitr Windows assistant $windowsVersion and DNS service $resolverVersion."
    if ($publisher) { Protect-SitrWindowsBinary $stage $publisher $signTool }
    $assembly=[Reflection.Assembly]::Load([IO.File]::ReadAllBytes($stage))
    $resources=@{'Sitr.terms'=$dictionary;'Sitr.dns'=$resolver;'Sitr.icon'=$icon;'Sitr.releases'=$catalog}
    $resources['Sitr.sites']=$sourceRules
    $resources['Sitr.wordmark']=$wordmark
    foreach($part in $webSdk.Keys){$resources["Sitr.Web.$part"]=$webSdk[$part]}
    foreach($item in $resources.GetEnumerator()){
        $data=$assembly.GetManifestResourceStream($item.Key)
        try {
            if(!$data -or (Get-FileHash -InputStream $data).Hash -ne (Get-FileHash -LiteralPath $item.Value).Hash){throw 'Desktop resource mismatch.'}
        } finally { if($data){$data.Dispose()} }
    }
    $embedded=$assembly.GetManifestResourceStream('Sitr.apk')
    try{
        if(!$embedded -or (Get-FileHash -InputStream $embedded -Algorithm SHA256).Hash -ne $hash){
            throw 'Embedded APK mismatch.'
        }
    }finally{if($embedded){$embedded.Dispose()}}
    $fields=[Reflection.BindingFlags]'Static,NonPublic'
    $activation=$assembly.GetType('Sitr.Activation.Activation',$true)
    if($activation.GetField('Digest',$fields).GetValue($null) -ne $hash -or
       $activation.GetField('VersionCode',$fields).GetValue($null) -ne $code -or
       $activation.GetField('Version',$fields).GetValue($null) -ne $version){throw 'Embedded version mismatch.'}
    if($Test) {
        & (Join-Path $PSScriptRoot 'Test-WindowsPackage.ps1') -Executable $stage -PublisherThumbprint $publisher -RequireWindowsSignature:$RequireWindowsSignature
    }
    if($CheckOnly) { Write-Output 'Build and verification passed. No release output written.'; return }
    $expected=(Get-FileHash -LiteralPath $stage -Algorithm SHA256).Hash
    if($SyncDesktop -and !(Test-Path -LiteralPath $release)){
        [IO.File]::Copy($apk,$release,$false)
        if((Get-FileHash -LiteralPath $release -Algorithm SHA256).Hash -ne $hash){throw 'Published APK mismatch.'}
    }
    foreach($target in $targets){
        if((Test-Path -LiteralPath $target) -and (Get-Item -LiteralPath $target).Attributes -band [IO.FileAttributes]::ReparsePoint){
            throw 'Cannot update a redirected output.'
        }
        if(!$publisher -and (Test-Path -LiteralPath $target) -and
            (Get-AuthenticodeSignature -LiteralPath $target).Status -ne 'NotSigned'){
            throw 'Refusing to overwrite a signed or unverifiable release with an unsigned build.'
        }
        [IO.File]::Copy($stage,$target,$true)
        if((Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash -ne $expected){throw 'Output mismatch.'}
        Get-Item -LiteralPath $target | Select-Object FullName,Length
    }
} finally {
    if (Test-Path -LiteralPath $stage -PathType Leaf) { Remove-Item -LiteralPath $stage }
    if ([IO.Directory]::Exists($buildDir)) { [IO.Directory]::Delete($buildDir, $false) }
    if (Test-Path -LiteralPath $icon -PathType Leaf) { Remove-Item -LiteralPath $icon }
}
} finally {
    if([IO.File]::Exists($dictionary)){[IO.File]::Delete($dictionary)}
    if([IO.File]::Exists($resolver)){[IO.File]::Delete($resolver)}
    foreach ($extension in '.rc','.syso') { [IO.File]::Delete($resolver+$extension) }
}
} finally { $payload.Dispose() }
