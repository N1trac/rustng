# Verify the final DEX, because JVM tests run before shrinking and cannot catch JNI registration failures.
param(
    [Parameter(Mandatory)] [string] $Apk,
    [string] $Sdk = $env:ANDROID_HOME
)
$ErrorActionPreference = 'Stop'
$analyzer = Join-Path $Sdk 'cmdline-tools/latest/bin/apkanalyzer.bat'
$apkPath = (Resolve-Path -LiteralPath $Apk).Path
$code = & $analyzer dex code --class com.v2ray.ang.service.TProxyService $apkPath
if ($LASTEXITCODE) { throw 'Cannot inspect TProxyService in release APK' }

# RegisterNatives in hev-socks5-tunnel/src/hev-jni.c expects every entry, even unused ones.
$expected = @(
    'TProxyStartService(Ljava/lang/String;I)Z'
    'TProxyStopService()Z'
    'TProxyIsRunning()Z'
    'TProxyGetStats()[J'
)
$methods = $code | Where-Object { $_ -cmatch '^\.method .*\bstatic\b.*\bnative\b' } |
    ForEach-Object { ($_.Trim() -split '\s+')[-1] }
$missing = $expected | Where-Object { $_ -cnotin $methods }
if ($missing) { throw "Missing HEV native methods in $Apk - $missing" }

Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [IO.Compression.ZipFile]::OpenRead($apkPath)
try {
    $abis = $zip.Entries | ForEach-Object {
        if ($_.FullName -match '^lib/([^/]+)/libgojni\.so$') { $Matches[1] }
    }
    if (!$abis) { throw 'No Xray library in APK' }
    if ($zip.Entries.FullName -match '/libffi_bridge\.so$') {
        # JVM tests cannot detect R8 making a Gson-only model abstract.
        foreach ($model in 'DnsRoute', 'ParsedLink') {
            $type = 'com.v2ray.ang.handler.RustBackend$' + $model
            $dex = & $analyzer dex code --class $type $apkPath
            if ($LASTEXITCODE -or !($dex -cmatch '^\.class ') -or
                ($dex -cmatch '^\.class .*\babstract\b') -or
                !($dex -cmatch '^\.method .*constructor <init>\(')) {
                throw "Missing or non-instantiable Rust JSON model: $type"
            }
            Write-Output "$model - concrete JSON model verified"
        }
    }
    foreach ($abi in $abis) {
        foreach ($lib in 'libhev-socks5-tunnel.so', 'libhevsockstun.so', 'libgojni.so') {
            if (!$zip.GetEntry("lib/$abi/$lib").Length) { throw "Missing $lib for $abi" }
        }
        Write-Output "$abi - HEV JNI table and native libraries verified"
    }
} finally {
    $zip.Dispose()
}
