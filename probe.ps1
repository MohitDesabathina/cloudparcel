param([ValidateSet('evidence','target')][string]$Capture='evidence')
$ErrorActionPreference='Stop'
$run=[guid]::NewGuid().ToString('N')
$env:JAVA_TOOL_OPTIONS="-Dparcel.probe=$run"
$bytes=[Text.Encoding]::ASCII.GetBytes(('A'*5242880)+'end')
$sha=[Security.Cryptography.SHA256]::Create()
function Get-Digest([byte[]]$value){return ([BitConverter]::ToString($sha.ComputeHash($value))).Replace('-','').ToLowerInvariant()}
$digest=Get-Digest $bytes
$first=[Text.Encoding]::ASCII.GetBytes('A'*5242880)
$tail=[Text.Encoding]::ASCII.GetBytes('end')
$head=@{'X-Parcel'='local'}
$id=[guid]::NewGuid().ToString()
$env:JAVA_TOOL_OPTIONS="-Dparcel.probe=$run"
foreach($round in 1,2){
 $env:JAVA_TOOL_OPTIONS="-Dparcel.probe=$run -Dparcel.round=$round"

 $start=Get-Date
 $log="evidence\$run-$round.log"
 $psi=New-Object System.Diagnostics.ProcessStartInfo
 $psi.FileName=$env:ComSpec
 $psi.Arguments="/d /c run.bat > $log 2>&1"
 $psi.WorkingDirectory=$pwd.Path
 $psi.UseShellExecute=$false
 $psi.CreateNoWindow=$true
 $proc=[Diagnostics.Process]::Start($psi)
 try {
  $url=$null
  for($i=0;$i -lt 360;$i++){
   if($proc.HasExited){throw 'Startup failed'}
   $line=Get-Content $log -ErrorAction SilentlyContinue | Where-Object {$_ -like 'CloudParcel http*'} | Select-Object -First 1
   if($line -match 'http://127\.0\.0\.1:\d+'){$url=$Matches[0];break}
   Start-Sleep -Milliseconds 250
  }
  if(!$url){throw 'Timed out'}
  $file=Invoke-RestMethod "$url/api" -Method Post -ContentType application/json -Headers $head -Body (@{bytes=$bytes.Length;digest=$digest}|ConvertTo-Json)
  if($round -eq 1){
   $key=$file.id
   $part=$first
  }else{
   if($file.id -ne $key -or $file.parts.Count -ne 1){throw 'Resume failed'}
   $part=$tail
  }
  $n=$round-1
  $null=Invoke-RestMethod "$url/api/$key/$n" -Method Put -ContentType application/octet-stream -Headers @{'X-Parcel'='local';'X-Digest'=(Get-Digest $part)} -Body $part
  if($round -eq 2){
   $null=Invoke-RestMethod "$url/api/$key/finish" -Method Post -Headers $head
   for($n=0;$n -lt 60;$n++){
    if((Invoke-RestMethod "$url/api").files[0].state -eq 'Clean'){break}
    Start-Sleep -Milliseconds 500
   }
   $link=(Invoke-RestMethod "$url/api/$key/link" -Method Post -Headers $head).url
   $out=".runtime/$run.download"
   Invoke-WebRequest -UseBasicParsing "$url$link" -OutFile $out
   if((Get-FileHash $out).Hash -ne $digest){throw 'Digest mismatch'}
   Write-Output 'Verified restart, scan and signed download'

   foreach($mode in 'light','dark'){
    $edge='C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe'
    $argsList="--headless --disable-gpu --disable-background-networking --no-first-run --user-data-dir=""$pwd\.runtime\$run-$mode"" --window-size=1400,950 --virtual-time-budget=3000 --screenshot=""$pwd\$Capture\$mode.png"" $url/#$mode"
    $browser=Start-Process -FilePath $edge -WindowStyle Hidden -ArgumentList $argsList -PassThru
    if(!$browser.WaitForExit(30000) -or !(Test-Path "$Capture/$mode.png")){throw 'Capture failed'}
   }
  }
 } finally {
  New-Item -ItemType File ".runtime/$run-$round.stop" | Out-Null
  if(!$proc.WaitForExit(30000)){throw 'Shutdown timeout'}
  Write-Output "Launcher exit $($proc.ExitCode) in $(((Get-Date)-$start).TotalSeconds)s $log"
  if($proc.ExitCode -ne 0){throw 'Launcher failed'}
 }
}

