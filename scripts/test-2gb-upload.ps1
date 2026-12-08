[CmdletBinding()]
param(
    [string]$BaseUrl = "http://localhost:8080"
)

$ErrorActionPreference = "Stop"
$expectedBytes = [long]2147483648
$runId = [guid]::NewGuid().ToString("N")
$testDirectory = Join-Path $env:TEMP "storage-service-large-upload-test-$runId"
$testFile = Join-Path $testDirectory "payload-2g.bin"
$responseFile = Join-Path $testDirectory "upload-response.json"
$userId = "large-upload-test-$([guid]::NewGuid().ToString('N'))"
$createdTestFile = $false
$uploadedFileId = $null
$uploadVerified = $false
$serverFileCleaned = $false

New-Item -ItemType Directory -Path $testDirectory -Force | Out-Null
if (Test-Path -LiteralPath $testFile) {
    throw "Test file already exists at '$testFile'. Remove that exact file before running this test again."
}

try {
    $stream = [System.IO.File]::Open(
        $testFile,
        [System.IO.FileMode]::CreateNew,
        [System.IO.FileAccess]::Write,
        [System.IO.FileShare]::None
    )
    $stream.Dispose()
    $createdTestFile = $true

    & fsutil.exe sparse setflag $testFile | Out-Null
    if ($LASTEXITCODE -ne 0) {
        throw "Could not mark the test file as sparse. This script requires an NTFS volume and fsutil.exe."
    }

    $stream = [System.IO.File]::OpenWrite($testFile)
    try {
        $stream.SetLength($expectedBytes)
    }
    finally {
        $stream.Dispose()
    }

    $actualBytes = (Get-Item -LiteralPath $testFile).Length
    if ($actualBytes -ne $expectedBytes) {
        throw "Generated file has $actualBytes bytes; expected $expectedBytes."
    }

    Write-Host "Uploading a sparse test file of $expectedBytes bytes to $BaseUrl ..."
    $httpStatus = & curl.exe --silent --show-error --output $responseFile --write-out "%{http_code}" `
        --request POST "$BaseUrl/api/files" `
        --header "X-User-Id: $userId" `
        --form "file=@$testFile;type=application/octet-stream" `
        --form "visibility=PRIVATE"
    $curlExitCode = $LASTEXITCODE

    if ($curlExitCode -ne 0) {
        throw "curl.exe failed with exit code $curlExitCode."
    }
    Write-Host "Upload HTTP status: $httpStatus"
    if ($httpStatus -ne "201") {
        $responseBody = if (Test-Path -LiteralPath $responseFile) {
            Get-Content -LiteralPath $responseFile -Raw
        } else {
            "(no response body)"
        }
        Write-Host "Upload response:"
        Write-Host $responseBody
        throw "Upload returned HTTP $httpStatus. Response: $responseBody"
    }

    $uploadResponse = Get-Content -LiteralPath $responseFile -Raw | ConvertFrom-Json
    Write-Host "Upload response:"
    $uploadResponse | ConvertTo-Json -Depth 10 | Write-Host
    $uploadedFileId = $uploadResponse.id
    if ([long]$uploadResponse.size -ne $expectedBytes) {
        throw "API reported $($uploadResponse.size) bytes; expected $expectedBytes."
    }

    $uploadVerified = $true
}
finally {
    if ($uploadedFileId) {
        $deleteStatus = & curl.exe --silent --show-error --output NUL --write-out "%{http_code}" `
            --request DELETE "$BaseUrl/api/files/$uploadedFileId" `
            --header "X-User-Id: $userId"
        if ($LASTEXITCODE -eq 0 -and $deleteStatus -eq "204") {
            $serverFileCleaned = $true
            Write-Host "Cleanup HTTP status: $deleteStatus (uploaded test file deleted from the server)."
        } else {
            Write-Host "Cleanup HTTP status: $deleteStatus"
            Write-Warning "Could not clean up uploaded test file '$uploadedFileId'. Delete it manually using X-User-Id '$userId'."
        }
    }

    if ($createdTestFile -and (Test-Path -LiteralPath $testFile)) {
        Remove-Item -LiteralPath $testFile -Force
    }
    if (Test-Path -LiteralPath $responseFile) {
        Remove-Item -LiteralPath $responseFile -Force
    }
    if (Test-Path -LiteralPath $testDirectory) {
        Remove-Item -LiteralPath $testDirectory
    }
}

if ($uploadVerified) {
    if ($serverFileCleaned) {
        Write-Host "PASS: API accepted and reported exactly $expectedBytes bytes. The uploaded test file and local test file were cleaned up."
    } else {
        Write-Warning "Upload passed, but server cleanup was not confirmed. Check file '$uploadedFileId' for user '$userId'."
    }
}
