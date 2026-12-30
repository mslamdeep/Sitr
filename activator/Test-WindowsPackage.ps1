# Verify the actual release, without a phone, runtime installation or policy changes.
param(
    [Parameter(Mandatory=$true)][string]$Executable, [switch]$Launch,
    [switch]$RequireWindowsSignature,
    [string]$PublisherThumbprint=$env:SITR_WINDOWS_CERT_THUMBPRINT
)
$ErrorActionPreference='Stop'
if ([Threading.Thread]::CurrentThread.ApartmentState -ne 'STA') {throw 'Run with Windows PowerShell -STA.'}
Add-Type -AssemblyName PresentationFramework,PresentationCore,WindowsBase,System.Drawing,System.IO.Compression
$path=(Resolve-Path -LiteralPath $Executable).Path
$locked=[IO.File]::Open($path,'Open','Read','Read')
try {
if ($RequireWindowsSignature -or $PublisherThumbprint) {
    . (Join-Path $PSScriptRoot 'WindowsSigning.ps1')
    Assert-SitrPublisherId $PublisherThumbprint
    $tool=Get-SitrSignTool
    Assert-SitrWindowsSignature $path $PublisherThumbprint $tool
} else {
    Write-Warning 'Windows publisher identity is not being checked. Functional test only.'
}
$binary=[IO.File]::ReadAllBytes($path)
$app=[Reflection.Assembly]::Load($binary)
if ($RequireWindowsSignature -or $PublisherThumbprint) {
    $dns=$app.GetManifestResourceStream('Sitr.dns')
    try { Assert-SitrDnsSignature $dns $PublisherThumbprint $tool }
    finally { if ($dns) { $dns.Dispose() } }
    Write-Output 'Verified trusted signatures, pinned publisher and timestamps on the assistant and embedded DNS service.'
}
$static=[Reflection.BindingFlags]'Static,NonPublic'
$instance=[Reflection.BindingFlags]'Instance,NonPublic'
if($app.GetName().Name -ne 'Sitr-Activator'){throw 'Unexpected Windows executable name.'}
$version=$app.GetName().Version.ToString(3)
$apk=$app.GetManifestResourceStream('Sitr.apk')
try {
    $digest=(Get-FileHash -InputStream $apk -Algorithm SHA256).Hash
    $meta=$app.GetType('Sitr.Activation.Activation',$true)
    $expected=$meta.GetField('Digest',$static).GetValue($null)
    if($digest -ne $expected){throw 'Embedded Android package differs from the release registry.'}
    $android=$meta.GetField('Version',$static).GetValue($null)
} finally { $apk.Dispose() }
foreach($name in 'Sitr.terms','Sitr.dns','Sitr.Web.Core','Sitr.Web.Wpf','Sitr.Web.x64','Sitr.Web.x86','Sitr.Web.arm64','Sitr.Web.Setup','Sitr.icon'){
    $resource=$app.GetManifestResourceStream($name)
    if(!$resource -or $resource.Length -lt 1024){throw "Missing $name"}
    $resource.Dispose()
}
$icon=[Drawing.Icon]::ExtractAssociatedIcon($path)
if(!$icon){ throw 'No Explorer icon.' }
$icon.Dispose()
$icons=$app.GetManifestResourceStream('Sitr.icon')
try {
    $decoder=[Windows.Media.Imaging.IconBitmapDecoder]::new($icons,'PreservePixelFormat','OnLoad')
    $sizes=@($decoder.Frames | ForEach-Object { $_.PixelWidth } | Sort-Object -Unique)
    if($sizes.Count -ne 10 -or $sizes[0] -ne 16 -or $sizes[-1] -ne 256){throw 'Incomplete icon set.'}
} finally { $icons.Dispose() }
Write-Output "Windows $version includes Android $android ($digest), DNS, browser rules, WebView2 setup and icons."
$windowType=$app.GetType('Sitr.Activation.AssistantWindow',$true)
$i18n=$app.GetType('Sitr.Activation.I18n',$true)
$select=$i18n.GetMethod('Select',$static)
$tags=$i18n.GetField('Tags',$static).GetValue($null)
$desktop=$app.GetType('Sitr.Activation.DesktopText',$true)
foreach($tag in $tags){
    if(!$select.Invoke($null,@($tag,$false))){throw "Missing language $tag"}
    foreach($property in $desktop.GetProperties($static)){
        if([string]::IsNullOrWhiteSpace($property.GetValue($null,$null))){throw "Missing desktop string for $tag"}
    }
    $window=[Activator]::CreateInstance($windowType,$true)
    try {
        if(!$window.Icon -or $window.Icon.PixelWidth -ne 256){throw 'Missing window icon.'}
        $window.Content.Measure([Windows.Size]::new(1000,640))
        $window.Content.Arrange([Windows.Rect]::new(0,0,1000,640))
        $window.Content.UpdateLayout()
        foreach($id in 'phoneChoice','desktopChoice'){
            $button=$windowType.GetField($id,$instance).GetValue($window)
            if(!$button.IsEnabled -or $button.ActualWidth -lt 100 -or $button.ActualHeight -lt 100){throw "Missing $id in $tag"}
        }
        # Render the first-run tools screen directly. Do not enumerate USB or pair phones.
        $windowType.GetMethod('Tools',$instance).Invoke($window,[object[]]@([string]::Empty))
        $window.Content.UpdateLayout()
        $bottom=$windowType.GetField('bottom',$instance).GetValue($window)
        if($bottom.Children.Count -ne 3){throw "Missing Android tools options for $tag"}
        # A clean PC should offer exactly one primary installation action. Do not
        # click it or probe the real registry, network or installed browsers.
        if($app.GetName().Version -ge [version]'1.19.0.0') {
            $state=[Activator]::CreateInstance($app.GetType('Sitr.Activation.PcStatus'),$true)
            $dns=[Activator]::CreateInstance($app.GetType('Sitr.Activation.PcDns'),$true)
            $policies=[Activator]::CreateInstance($app.GetType('Sitr.Activation.PcPolicies'),$true)
            $selected=[Enum]::Parse($app.GetType('Sitr.Activation.PcOption'),'Words,Safe,YouTube')
            $policies.GetType().GetField('Ready',$instance).SetValue($policies,$selected)
            $state.GetType().GetField('Dns',$instance).SetValue($state,$dns)
            $state.GetType().GetField('Browsers',$instance).SetValue($state,$policies)
            $windowType.GetMethod('ShowPc',$instance).Invoke($window,[object[]]@($state,$null,$false))
            $window.Content.Measure([Windows.Size]::new(1000,640))
            $window.Content.Arrange([Windows.Rect]::new(0,0,1000,640))
            $window.Content.UpdateLayout()
            $primary=@($bottom.Children|Where-Object {$_.Tag -eq 'primary'})
            if($primary.Count -ne 1 -or !$primary[0].IsEnabled -or $primary[0].ActualWidth -lt 50 -or
               $primary[0].ActualHeight -lt 30 -or $primary[0] -ne $bottom.Children[0]) {
                throw "Missing combined protection action in $tag"
            }
            if($app.GetName().Version -ge [version]'1.20.0.0') {
                $main=$windowType.GetField('main',$instance).GetValue($window)
                $details=@($main.Children|Where-Object {$_ -is [Windows.Controls.Expander]})
                if($details.Count -ne 1 -or $details[0].IsExpanded -or
                   [Windows.Automation.AutomationProperties]::GetAutomationId($details[0]) -ne 'Sitr.PcDetails' -or
                   [Windows.Automation.AutomationProperties]::GetAutomationId($primary[0]) -ne 'Sitr.PcPrimary') {
                    throw "Expected a single action and folded PC details in $tag"
                }
                foreach($expanded in $true,$false){
                    $details[0].IsExpanded=$expanded
                    $window.Content.Measure([Windows.Size]::new(800,540))
                    $window.Content.Arrange([Windows.Rect]::new(0,0,800,540))
                    $window.Content.UpdateLayout()
                    if ($primary[0] -ne $bottom.Children[0] -or !$primary[0].IsEnabled -or
                        $primary[0].ActualHeight -lt 30 -or $details[0].ActualHeight -lt 16) {
                        throw "Unreachable PC action or details in $tag"
                    }
                }
            }
        }
    } finally { $window.Close() }
}
if ($tags.Length -ne 11){throw 'Unexpected language count.'}
Write-Output 'All 11 language choices, PC and Android buttons and initial tools pages passed.'
if($Launch){
    # Only launch on an isolated runner or when explicitly requested by a tester.
    if(Get-Process -Name 'Sitr-Activator' -ErrorAction SilentlyContinue){throw 'An assistant is already open.'}
    $proc=Start-Process -FilePath $path -WorkingDirectory "$env:WINDIR\System32" -WindowStyle Hidden -PassThru
    try {
        $timer=[Diagnostics.Stopwatch]::StartNew()
        while (!$proc.HasExited -and $proc.MainWindowHandle -eq 0 -and $timer.Elapsed.TotalSeconds -lt 25){
            Start-Sleep -Milliseconds 200
            $proc.Refresh()
        }
        if($proc.HasExited -or !$proc.Responding -or $proc.MainWindowHandle -eq 0){throw 'No responding assistant window.'}
        Add-Type -AssemblyName UIAutomationClient,UIAutomationTypes
        $window=[Windows.Automation.AutomationElement]::FromHandle($proc.MainWindowHandle)
        $filter=[Windows.Automation.PropertyCondition]::new([Windows.Automation.AutomationElement]::ControlTypeProperty,[Windows.Automation.ControlType]::Button)
        $controls=$window.FindAll([Windows.Automation.TreeScope]::Descendants,$filter)
        if($controls.Count -lt 3){throw 'Device picker missing from running executable.'}
        Write-Output "Actual launch passed, $($controls.Count) controls on $($proc.MainWindowTitle)."
    } finally {
        if(!$proc.HasExited){
            [void]$proc.CloseMainWindow()
            if(!$proc.WaitForExit(5000)){ $proc.Kill();throw 'Assistant did not exit cleanly.' }
        }
    }
    if($proc.ExitCode -ne 0){throw "Launch exited with code $($proc.ExitCode)."}
}
} finally { $locked.Dispose() }
