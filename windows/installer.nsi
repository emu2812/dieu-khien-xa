; Bộ cài Điều Khiển Xa — cài theo người dùng, không cần quyền quản trị
Unicode True
Name "Điều Khiển Xa"
OutFile "dist\Dieu-Khien-Xa-Setup.exe"
InstallDir "$LOCALAPPDATA\Programs\DieuKhienXa"
RequestExecutionLevel user
SetCompressor /SOLID lzma

Page directory
Page instfiles
UninstPage uninstConfirm
UninstPage instfiles

Section "Điều Khiển Xa"
  SetOutPath "$INSTDIR"
  File "dist\dieu-khien-xa.exe"
  WriteUninstaller "$INSTDIR\GoCaiDat.exe"
  CreateShortcut "$DESKTOP\Điều Khiển Xa.lnk" "$INSTDIR\dieu-khien-xa.exe"
  CreateDirectory "$SMPROGRAMS\Điều Khiển Xa"
  CreateShortcut "$SMPROGRAMS\Điều Khiển Xa\Điều Khiển Xa.lnk" "$INSTDIR\dieu-khien-xa.exe"
  CreateShortcut "$SMPROGRAMS\Điều Khiển Xa\Gỡ cài đặt.lnk" "$INSTDIR\GoCaiDat.exe"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\DieuKhienXa" "DisplayName" "Điều Khiển Xa"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\DieuKhienXa" "UninstallString" "$INSTDIR\GoCaiDat.exe"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\DieuKhienXa" "InstallLocation" "$INSTDIR"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\DieuKhienXa" "Publisher" "Điều Khiển Xa"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Run" "DieuKhienXa" '"$INSTDIR\dieu-khien-xa.exe" -nen'
  Exec '"$INSTDIR\dieu-khien-xa.exe"'
SectionEnd

Section "Uninstall"
  DeleteRegValue HKCU "Software\Microsoft\Windows\CurrentVersion\Run" "DieuKhienXa"
  DeleteRegKey HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\DieuKhienXa"
  Delete "$DESKTOP\Điều Khiển Xa.lnk"
  Delete "$SMPROGRAMS\Điều Khiển Xa\Điều Khiển Xa.lnk"
  Delete "$SMPROGRAMS\Điều Khiển Xa\Gỡ cài đặt.lnk"
  RMDir "$SMPROGRAMS\Điều Khiển Xa"
  Delete "$INSTDIR\dieu-khien-xa.exe"
  Delete "$INSTDIR\GoCaiDat.exe"
  RMDir "$INSTDIR"
SectionEnd
