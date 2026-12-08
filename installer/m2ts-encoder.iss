; m2ts エンコーダーのインストーラー(Inno Setup)
; ビルドは installer\build.ps1 から(GitHub Actions の .github/workflows/installer.yml が呼びます)。
; 入れる先は、ユーザーごとのフォルダ(管理者の権限は要りません)。アプリが自分で更新できるように、書きこめる場所に置きます。

#define AppName "m2ts エンコーダー"
#define AppVersion GetEnv("APP_VERSION")
#if AppVersion == ""
  #error APP_VERSION が、環境変数に入っていません(build.ps1 から呼んでください)
#endif

[Setup]
AppId={{6F0B6C2E-3B1D-4D0C-9A35-7C2A4E0D5B11}
AppName={#AppName}
AppVersion={#AppVersion}
AppVerName={#AppName} {#AppVersion}
AppPublisher=tatata17
AppPublisherURL=https://tatata17.github.io/m2ts-encoder/
AppSupportURL=https://tatata17.github.io/m2ts-encoder/
DefaultDirName={localappdata}\Programs\m2ts-encoder
DisableProgramGroupPage=yes
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
OutputDir=build\out
OutputBaseFilename=m2ts-encoder-setup
SetupIconFile=build\m2ts_encoder.ico
UninstallDisplayIcon={app}\m2ts_encoder.ico
UninstallDisplayName={#AppName}
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern

[Languages]
Name: "japanese"; MessagesFile: "compiler:Languages\Japanese.isl"

[Tasks]
Name: "desktopicon"; Description: "デスクトップにアイコンを作る"; GroupDescription: "追加のアイコン:"

[InstallDelete]
; 前に入れた Python を、先に片づける(同梱の Python の版を上げたとき、古い版のファイルと混ざらないように)
Type: filesandordirs; Name: "{app}\python"
Type: filesandordirs; Name: "{app}\__pycache__"

[Files]
; アプリを動かす Python(tkinter・pip・tkinterdnd2 入り)。PC に Python が入っていなくても動きます
Source: "build\python\*"; DestDir: "{app}\python"; Flags: recursesubdirs createallsubdirs ignoreversion
; アプリ本体。すでに、もっと新しい版が入っているとき(アプリの中で更新したあと)は、上書きしません
Source: "..\m2ts_encoder.pyw"; DestDir: "{app}"; Flags: ignoreversion; Check: ShouldInstallApp
Source: "build\m2ts_encoder.ico"; DestDir: "{app}"; Flags: ignoreversion

[Icons]
Name: "{userprograms}\{#AppName}"; Filename: "{app}\python\pythonw.exe"; Parameters: """{app}\m2ts_encoder.pyw"""; WorkingDir: "{app}"; IconFilename: "{app}\m2ts_encoder.ico"
Name: "{userdesktop}\{#AppName}"; Filename: "{app}\python\pythonw.exe"; Parameters: """{app}\m2ts_encoder.pyw"""; WorkingDir: "{app}"; IconFilename: "{app}\m2ts_encoder.ico"; Tasks: desktopicon

[Run]
Filename: "{app}\python\pythonw.exe"; Parameters: """{app}\m2ts_encoder.pyw"""; WorkingDir: "{app}"; Description: "{#AppName} を起動する"; Flags: nowait postinstall skipifsilent

[UninstallDelete]
; アプリを動かしている間にできたもの。設定(%LOCALAPPDATA%\m2ts_encoder)と「ログ」フォルダは、残します
Type: filesandordirs; Name: "{app}\python"
Type: filesandordirs; Name: "{app}\__pycache__"
Type: files; Name: "{app}\m2ts_encoder.pyw"
Type: files; Name: "{app}\m2ts_encoder.pyw.bak"
Type: files; Name: "{app}\TsSplitter.exe"
Type: files; Name: "{app}\ffmpeg.exe"
Type: files; Name: "{app}\ffprobe.exe"
Type: dirifempty; Name: "{app}"

[Code]
// 入っている m2ts_encoder.pyw から、版番号(APP_VERSION = "…")を読む。読めなければ、空
function ReadAppVersion(const FileName: String): String;
var
  Lines: TArrayOfString;
  I, P: Integer;
  S: String;
begin
  Result := '';
  if not LoadStringsFromFile(FileName, Lines) then
    Exit;
  for I := 0 to GetArrayLength(Lines) - 1 do
  begin
    S := Lines[I];
    if Pos('APP_VERSION = "', S) = 1 then
    begin
      Delete(S, 1, Length('APP_VERSION = "'));
      P := Pos('"', S);
      if P > 0 then
        Result := Copy(S, 1, P - 1);
      Exit;
    end;
  end;
end;

// 「2026.12.05.2」の先頭の数字を取り出して、S からは取りのぞく
function TakePart(var S: String): Integer;
var
  P: Integer;
begin
  P := Pos('.', S);
  if P = 0 then
  begin
    Result := StrToIntDef(S, 0);
    S := '';
  end
  else
  begin
    Result := StrToIntDef(Copy(S, 1, P - 1), 0);
    Delete(S, 1, P);
  end;
end;

// A が B より新しい版か
function IsNewer(A, B: String): Boolean;
var
  X, Y: Integer;
begin
  Result := False;
  while (A <> '') or (B <> '') do
  begin
    X := TakePart(A);
    Y := TakePart(B);
    if X <> Y then
    begin
      Result := X > Y;
      Exit;
    end;
  end;
end;

function ShouldInstallApp: Boolean;
var
  Existing: String;
begin
  Existing := ExpandConstant('{app}\m2ts_encoder.pyw');
  Result := (not FileExists(Existing)) or (not IsNewer(ReadAppVersion(Existing), '{#AppVersion}'));
end;
