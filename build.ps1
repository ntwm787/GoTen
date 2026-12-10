param([Parameter(Mandatory)][string]$Sdk)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$root = $PSScriptRoot
$tools = Join-Path $Sdk 'build-tools/36.0.0'
$android = Join-Path $Sdk 'platforms/android-36/android.jar'
$output = Join-Path $root 'build'
$classes = Join-Path $output 'classes'
$dex = Join-Path $output 'dex'
New-Item -ItemType Directory -Force -Path $classes,$dex | Out-Null
$libraries = Join-Path $output 'mapsforge'
New-Item -ItemType Directory -Force -Path $libraries | Out-Null
$dependencies = @()
foreach ($module in 'mapsforge-core','mapsforge-map','mapsforge-map-reader','mapsforge-map-android','mapsforge-themes','androidsvg') {
    $coordinate = if ($module -eq 'androidsvg') { 'com/caverock/androidsvg/1.4/androidsvg-1.4.jar' }
        else { "org/mapsforge/$module/0.25.0/$module-0.25.0.jar" }
    $jarFile = Join-Path $libraries "$module.jar"
    if (!(Test-Path -LiteralPath $jarFile)) {
        Invoke-WebRequest "https://repo.maven.apache.org/maven2/$coordinate" -OutFile "$jarFile.part"
        Move-Item -LiteralPath "$jarFile.part" -Destination $jarFile
    }
    $dependencies += $jarFile
}
& python "$root/native/build_voice.py" $Sdk
$sources = @(Get-ChildItem -LiteralPath (Join-Path $root 'src') -Filter '*.java' -Recurse |
    Select-Object -ExpandProperty FullName)
& javac -encoding UTF-8 --release 8 -cp (($dependencies + $android) -join ';') -d $classes @sources
& jar cf "$output/classes.jar" -C $classes .
& "$tools/d8.bat" --min-api 23 --lib $android --output $dex "$output/classes.jar" @dependencies
& "$tools/aapt2.exe" compile --dir "$root/res" -o "$output/resources.zip"
$overview = Join-Path $output 'world.map'
$places = Join-Path $output 'places.zip'
if (!(Test-Path -LiteralPath $places)) {
    Invoke-WebRequest 'https://www2.census.gov/geo/docs/maps-data/data/gazetteer/2025_Gazetteer/2025_Gaz_place_national.zip' -OutFile "$places.part"
    Move-Item -LiteralPath "$places.part" -Destination $places
}
if ((Get-FileHash -LiteralPath $places).Hash -ne '49644173A453469D9BD77FB7A493B027F87567E209EDAF2078AAC7543AC2EE29') {
    throw 'The Census places archive differs from the verified build input.'
}
if (!(Test-Path -LiteralPath $overview)) {
    Invoke-WebRequest 'https://ftp-stud.hs-esslingen.de/pub/Mirrors/download.mapsforge.org/maps/v5/world/world.map' -OutFile "$overview.part"
    Move-Item -LiteralPath "$overview.part" -Destination $overview
}
if ((Get-FileHash -LiteralPath $overview).Hash -ne 'BDD823794578F3AA289E9A93D085847A3C6DDC26C9173A0AC390CB654AFC190E') {
    throw 'The Mapsforge overview differs from the verified build input.'
}
& "$tools/aapt2.exe" link -I $android --manifest "$root/AndroidManifest.xml" --version-code 63 --version-name 1.3 -o "$output/unsigned.apk" "$output/resources.zip"
$zip = [IO.Compression.ZipFile]::Open("$output/unsigned.apk", [IO.Compression.ZipArchiveMode]::Update)
try {
    [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, "$dex/classes.dex", 'classes.dex') | Out-Null
    [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $overview, 'assets/world.map') | Out-Null
    [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $places, 'assets/places.zip') | Out-Null
    foreach ($abi in 'arm64-v8a','armeabi-v7a','x86_64','x86') {
        [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip,
            "$output/voice-libs/$abi/libgotenvoice.so", "lib/$abi/libgotenvoice.so") | Out-Null
    }
    [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip,
        "$output/codec2-source/COPYING", 'assets/voice/Codec2-COPYING.txt') | Out-Null
    foreach ($file in 'voice.c','build_voice.py','Codec2-source.txt') {
        [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, "$root/native/$file", "assets/voice/$file") | Out-Null
    }
    $themes = [IO.Compression.ZipFile]::OpenRead((Join-Path $libraries 'mapsforge-themes.jar'))
    try {
        foreach ($theme in $themes.Entries) {
            if (!$theme.FullName.StartsWith('assets/') -or !$theme.Name) { continue }
            $inputStream = $theme.Open()
            try {
                $outputStream = $zip.CreateEntry($theme.FullName).Open()
                try { $inputStream.CopyTo($outputStream) } finally { $outputStream.Dispose() }
            } finally { $inputStream.Dispose() }
        }
    } finally { $themes.Dispose() }
} finally {
    $zip.Dispose()
}
& "$tools/zipalign.exe" -f 4 "$output/unsigned.apk" "$output/aligned.apk"
$key = Join-Path $output 'debug.keystore'
if (!(Test-Path -LiteralPath $key)) {
    & keytool -genkeypair -keystore $key -storepass android -keypass android -alias androiddebugkey -dname 'CN=Android Debug,O=GoTen,C=US' -keyalg RSA -keysize 2048 -validity 10000
}
& "$tools/apksigner.bat" sign --ks $key --ks-pass pass:android --out "$output/GoTen-1.3.apk" "$output/aligned.apk"
& "$tools/apksigner.bat" verify "$output/GoTen-1.3.apk"
