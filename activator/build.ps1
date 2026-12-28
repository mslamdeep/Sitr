param([string]$OutputFile, [switch]$Test, [switch]$SyncDesktop)
$ErrorActionPreference='Stop'
$root=Split-Path -Parent $PSScriptRoot
# Optional Authenticode publishing. Select an existing certificate by its
# public thumbprint. The signing key stays in the Windows certificate store.
$publisher=$env:SITR_WINDOWS_CERT_THUMBPRINT
if ($publisher) {
    if ($publisher -notmatch '^[a-fA-F0-9]{40}$') {throw 'Invalid Windows publisher thumbprint.'}
    $selected=Get-ChildItem -LiteralPath Cert:\CurrentUser\My -CodeSigningCert |
        Where-Object { $_.Thumbprint -eq $publisher -and $_.HasPrivateKey }
    if (!$selected -or !$selected.Verify()) {throw 'A trusted Windows code signing certificate with a private key is required.'}
    $signTool=(Get-Command signtool.exe -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source
    $toolSignature=Get-AuthenticodeSignature -LiteralPath $signTool
    if ($toolSignature.Status -ne 'Valid' -or $toolSignature.SignerCertificate.Subject -notmatch 'O=Microsoft Corporation(,|$)') {
        throw 'Use Microsoft SignTool from the Windows SDK.'
    }
}
function Protect-SitrWindowsBinary([string]$File) {
    if (!$publisher) {return}
    & $signTool sign /sha1 $publisher /fd SHA256 /tr http://timestamp.digicert.com /td SHA256 $File
    if ($LASTEXITCODE -ne 0) {throw 'Windows signing or timestamping failed.'}
    $proof=Get-AuthenticodeSignature -LiteralPath $File
    if ($proof.Status -ne 'Valid' -or $proof.SignerCertificate.Thumbprint -ne $publisher -or !$proof.TimeStamperCertificate) {
        throw 'Windows publisher or timestamp verification failed.'
    }
}
$apk=Join-Path $root 'app\build\outputs\apk\release\app-release.apk'
$catalog=Join-Path $PSScriptRoot 'releases.csv'
# After a clean, the signed release in the project folder is the only APK.
if (!(Test-Path -LiteralPath $apk -PathType Leaf)) {
    $published=Get-Content -LiteralPath $catalog -Tail 1
    if ($published -cnotmatch '^[1-9][0-9]*,([0-9]+\.[0-9]+\.[0-9]+),([0-9A-F]{64})$') {throw 'Invalid release history.'}
    $apk=Join-Path $root "Sitr-$($Matches[1])-release.apk"
    if ((Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash -cne $Matches[2]) {throw 'Published APK mismatch.'}
}
$certificate='05377d48040a5310cedb7809524579f13f014f27f2e0108d66fec574ce51de18'
$sdk=$env:ANDROID_HOME
if(!$sdk){$sdk=$env:ANDROID_SDK_ROOT}
if(!$sdk){$sdk=Join-Path $env:LOCALAPPDATA 'Android\Sdk'}
$tools=Get-ChildItem -LiteralPath (Join-Path $sdk 'build-tools') -Directory |
    Where-Object { $_.Name -match '^\d+\.\d+\.\d+$' -and
        (Test-Path -LiteralPath (Join-Path $_.FullName 'apksigner.bat')) -and
        (Test-Path -LiteralPath (Join-Path $_.FullName 'aapt.exe')) } |
    Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1
if(!$tools){throw 'Install Android SDK Build Tools to verify the signed APK.'}

# Use the verified manifest, never an APK filename or a modification date.
$payload=[IO.File]::Open($apk,'Open','Read','Read')
try {
$proof=& (Join-Path $tools.FullName 'apksigner.bat') verify --verbose --print-certs $apk
if($LASTEXITCODE -ne 0 -or !($proof -match '^Verified using v[23] scheme .*: true$') -or
   !($proof -match '^Number of signers: 1$') -or !($proof -match "^Signer #1 certificate SHA-256 digest: $certificate$")){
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
    if([version]$version -le [version]$lastName){throw 'Increment Android versionName for the new public release.'}
    $entry="$code,$version,$hash"
    [IO.File]::WriteAllText($catalog,($history+[Environment]::NewLine+$entry+[Environment]::NewLine),[Text.Encoding]::ASCII)
}
Write-Output "Verified app.sitr.local $version ($code)"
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
    $photo=foreach($name in 'PHOTO_EXACT','PHOTO_PHRASES'){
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
            & $go test -count=1 .
            if($LASTEXITCODE -ne 0){throw 'Windows DNS tests failed'}
        }
        & $go build -trimpath -buildvcs=false -ldflags '-s -w' -o $resolver .
        if($LASTEXITCODE -ne 0){throw 'Windows DNS service compilation failed'}
        Protect-SitrWindowsBinary $resolver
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
$sourceNames='Assistant.cs','Layout.cs','FollowUp.cs','GoogleTools.cs','Activation.cs','AndroidFacts.cs','Smart.cs','Wireless.cs','WifiPicker.cs','PairingQr.cs','SettingsLinks.cs','PcBrowser.cs','PcSettings.cs','PcNetwork.cs','PcService.cs','PcController.cs','PcPage.cs','PcImages.cs','PcImageResults.cs'
$sourceNames+='I18n.cs'
$files=@($sourceNames | ForEach-Object { Join-Path $PSScriptRoot $_ })
Add-Type -AssemblyName PresentationFramework,PresentationCore,WindowsBase,System.Xaml,System.IO.Compression
$webSdk=Get-SitrWebViewSdk
$webResources=foreach($part in $webSdk.Keys){"/resource:$($webSdk[$part]),Sitr.Web.$part"}
$lib=@([Windows.Window].Assembly.Location,[Windows.Media.DrawingVisual].Assembly.Location,[Windows.DependencyObject].Assembly.Location,[System.Xaml.XamlReader].Assembly.Location,'System.IO.Compression.dll','System.Core.dll','System.dll','System.ServiceProcess.dll')
$lib+=@($webSdk.Core,$webSdk.Wpf)
if ($Test) {
    $testInputs=@($files)+@((Join-Path $PSScriptRoot 'ActivationTests.cs'),(Join-Path $PSScriptRoot 'AndroidFactsTests.cs'),(Join-Path $PSScriptRoot 'WirelessTests.cs'))
    $testInputs+=@('PcBrowserTests','PcNetworkTests','PcControllerTests','PcImageResultsTests' | ForEach-Object { Join-Path $PSScriptRoot ($_.ToString()+'.cs') })
    $cp=New-Object System.CodeDom.Compiler.CompilerParameters
    $cp.GenerateInMemory=$true
    $cp.CompilerOptions='/codepage:65001 /resource:"'+$apk+'",Sitr.apk /resource:"'+$catalog+'",Sitr.releases /resource:"'+$dictionary+'",Sitr.terms /resource:"'+$resolver+'",Sitr.dns'
    foreach($part in $webSdk.Keys){$cp.CompilerOptions+=' /resource:"'+$webSdk[$part]+'",Sitr.Web.'+$part}
    foreach($ref in $lib){[void]$cp.ReferencedAssemblies.Add($ref)}
    $compiler=New-Object Microsoft.CSharp.CSharpCodeProvider
    $ut=$compiler.CompileAssemblyFromFile($cp,[string[]]$testInputs)
    if ($ut.Errors.HasErrors) { $ut.Errors | ForEach-Object { $_.ToString() };throw "Test compilation failed" }
    # Tests also assert the original Arabic copy. Never write the user's preference.
    [void]$ut.CompiledAssembly.GetType('Sitr.Activation.I18n').GetMethod('Select',[Reflection.BindingFlags]'Static,NonPublic').Invoke($null,@('ar',$false))
    foreach($suite in 'AndroidFactsTests','ActivationTests','WirelessTests','PcBrowserTests','PcNetworkTests','PcControllerTests','PcImageResultsTests'){
        $ut.CompiledAssembly.GetType("Sitr.Activation.$suite").GetMethod('Run',[Reflection.BindingFlags]'Static,NonPublic').Invoke($null,$null)
        Write-Output "$suite passed"
    }
}
$assistant=Join-Path $root 'Sitr-Activator.exe'
if(!$OutputFile){$OutputFile=$assistant;$SyncDesktop=$true}
$OutputFile=[IO.Path]::GetFullPath($OutputFile)
if([IO.Path]::GetExtension($OutputFile) -ine '.exe'){throw 'An .exe output path is required.'}
[void][IO.Directory]::CreateDirectory((Split-Path -Parent $OutputFile))
$targets=@($OutputFile)
# Keep both user-facing files in the same folder, even on future signed builds.
if($SyncDesktop -and $OutputFile -ne $assistant){$targets+=$assistant}
if($assistant -in $targets -and (Test-Path -LiteralPath $assistant)){
    $existing=Get-Item -LiteralPath $assistant
    if($existing.VersionInfo.ProductName -ne 'Sitr Activator' -or ($existing.Attributes -band [IO.FileAttributes]::ReparsePoint)){
        throw 'Project target is not a regular Sitr Activator executable.'
    }
}
$release=Join-Path $root "Sitr-$version-release.apk"
if($SyncDesktop -and (Test-Path -LiteralPath $release)){
    if(((Get-Item -LiteralPath $release).Attributes -band [IO.FileAttributes]::ReparsePoint) -or
       (Get-FileHash -LiteralPath $release -Algorithm SHA256).Hash -ne $hash){
        throw 'Refusing to replace an existing APK with a different build.'
    }
}
foreach($item in @(Get-Process -Name Sitr-Activator -ErrorAction SilentlyContinue)){
    if($item.Path -in $targets){throw 'Close the running Sitr Activator and rebuild to refresh its embedded Android app.'}
}
$stage=Join-Path (Split-Path -Parent $OutputFile) ("sitr-compile-"+[guid]::NewGuid().ToString('N')+".exe")
$icon=Join-Path ([IO.Path]::GetTempPath()) ("sitr-icon-"+[guid]::NewGuid().ToString('N')+".ico")
try {
    # Use the Android launcher's own paths for the Windows application icon.
    $v=[Windows.Media.DrawingVisual]::new()
    $dc=$v.RenderOpen()
    [xml]$vector=[IO.File]::ReadAllText((Join-Path $root 'app\src\main\res\drawable\ic_sitr.xml'))
    foreach($part in $vector.vector.path){
        $fill=[Windows.Media.BrushConverter]::new().ConvertFromString($part.fillColor)
        $pen=$null
        if($part.strokeColor){
            $pen=[Windows.Media.Pen]::new([Windows.Media.BrushConverter]::new().ConvertFromString($part.strokeColor),[double]$part.strokeWidth)
            $pen.LineJoin='Round';$pen.StartLineCap='Round';$pen.EndLineCap='Round'
        }
        $dc.DrawGeometry($fill,$pen,[Windows.Media.Geometry]::Parse($part.pathData))
    }
    $dc.Close()
    $image=[Windows.Media.Imaging.RenderTargetBitmap]::new(96,96,96,96,[Windows.Media.PixelFormats]::Pbgra32)
    $image.Render($v)
    $stream=[IO.MemoryStream]::new()
    $png=[Windows.Media.Imaging.PngBitmapEncoder]::new()
    $png.Frames.Add([Windows.Media.Imaging.BitmapFrame]::Create($image))
    $png.Save($stream)
    $writer=[IO.BinaryWriter]::new([IO.File]::Open($icon,[IO.FileMode]::CreateNew))
    try{
        $writer.Write([byte[]](0,0,1,0,1,0,96,96,0,0,1,0,32,0))
        $writer.Write([int]$stream.Length);$writer.Write([int]22);$writer.Write($stream.ToArray())
    }finally{$writer.Dispose();$stream.Dispose()}
    $refs=$lib | ForEach-Object {"/reference:$_"}
    $manifest=Join-Path $PSScriptRoot 'activator.manifest'
    & "$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319\csc.exe" /nologo /target:winexe /codepage:65001 /optimize+ /platform:anycpu "/win32manifest:$manifest" "/win32icon:$icon" "/resource:$apk,Sitr.apk" "/resource:$catalog,Sitr.releases" "/resource:$dictionary,Sitr.terms" "/resource:$resolver,Sitr.dns" "/out:$stage" @webResources @refs @files
    if ($LASTEXITCODE -ne 0){throw 'Windows build failed'}
    Protect-SitrWindowsBinary $stage
    $assembly=[Reflection.Assembly]::Load([IO.File]::ReadAllBytes($stage))
    $resources=@{'Sitr.terms'=$dictionary;'Sitr.dns'=$resolver}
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
    $expected=(Get-FileHash -LiteralPath $stage -Algorithm SHA256).Hash
    if($SyncDesktop -and !(Test-Path -LiteralPath $release)){
        [IO.File]::Copy($apk,$release,$false)
        if((Get-FileHash -LiteralPath $release -Algorithm SHA256).Hash -ne $hash){throw 'Published APK mismatch.'}
    }
    foreach($target in $targets){
        if((Test-Path -LiteralPath $target) -and (Get-Item -LiteralPath $target).Attributes -band [IO.FileAttributes]::ReparsePoint){
            throw 'Cannot update a redirected output.'
        }
        [IO.File]::Copy($stage,$target,$true)
        if((Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash -ne $expected){throw 'Output mismatch.'}
        Get-Item -LiteralPath $target | Select-Object FullName,Length
    }
} finally {
    if (Test-Path -LiteralPath $stage -PathType Leaf) { Remove-Item -LiteralPath $stage }
    if (Test-Path -LiteralPath $icon -PathType Leaf) { Remove-Item -LiteralPath $icon }
}
} finally {
    if([IO.File]::Exists($dictionary)){[IO.File]::Delete($dictionary)}
    if([IO.File]::Exists($resolver)){[IO.File]::Delete($resolver)}
}
} finally { $payload.Dispose() }
