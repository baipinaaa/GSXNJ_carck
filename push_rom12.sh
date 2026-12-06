#!/usr/bin/env bash
# 把本地拿到的 Android 12 ROM 投放进 VPhoneGaGa 的下载目录。
#
# 原理：DownloadRomWorker.run() 第一句就是 verifyDownloadedFile(true)，
# 通过就置 STATUS_DOWNLOAD_FILE_SUCCESS 并直接跳到解压，不联网、不查授权。
# 校验只有两条：file.length() == uncompressedSize 且 md5 匹配。
# 所以只要文件字节完全正确、放对位置、叫对名字，服务端的 401 就被绕开了。
#
# 用法：./push_rom12.sh
set -euo pipefail

PKG=com.vphonegaga.titan
# ROM 是反编译产物，不入库，放在仓库外层的 work/rom12 下。
# 以脚本自身位置为基准找上层，避免"从哪个目录执行"带来的差异；也可用 SRC=... 覆盖。
# 注意：adb 是 Windows 程序，路径里带 ".." 它不认，所以先用 pwd -W 解成干净的
# Windows 绝对路径（F:/...）再交给它。
HERE=$(cd "$(dirname "$0")" && pwd)
ROMDIR=$(cd "$HERE/../work/rom12" && pwd -W)
SRC=${SRC:-$ROMDIR/androidfs_12.0.0_64.7z}
DIR=/storage/emulated/0/Android/data/$PKG/files/Download
# 文件名必须与服务端 update.xml 下发的保持一致，客户端据此拼 downloadFilePath。
NAME=VPhoneGaGa_5.2.7_7152_androidfs_1200_64.7z
DST=$DIR/$NAME

EXPECT_SIZE=671569642
EXPECT_MD5=8006a3ecebff034d3220363d3129b587

echo "== 1. 源文件校验"
[ -f "$SRC" ] || { echo "缺文件: $SRC"; exit 1; }
SIZE=$(stat -c%s "$SRC")
ACT_MD5=$(md5sum "$SRC" | cut -d' ' -f1)
echo "   size=$SIZE  (期望 $EXPECT_SIZE)"
echo "   md5=$ACT_MD5"
[ "$SIZE" = "$EXPECT_SIZE" ] || { echo "  大小不符，中止"; exit 1; }
[ "$ACT_MD5" = "$EXPECT_MD5" ] || { echo "  md5 不符，中止"; exit 1; }
echo "   OK"

echo "== 2. 等设备"
adb wait-for-device
adb shell "echo ready" >/dev/null
echo "   $(adb devices | grep -c 'device$') 台在线"

echo "== 3. 剩余空间"
adb shell "df /data | tail -1" || true

echo "== 4. 建目录"
MSYS_NO_PATHCONV=1 adb shell "mkdir -p $DIR"

echo "== 5. 推送 (671MB，稍候)"
MSYS_NO_PATHCONV=1 adb push "$SRC" "$DST"

echo "== 6. 设备侧复核"
MSYS_NO_PATHCONV=1 adb shell "ls -l '$DST'"
GOT_SIZE=$(MSYS_NO_PATHCONV=1 adb shell "stat -c%s '$DST'" | tr -d '\r')
echo "   设备上 size=$GOT_SIZE"
[ "$GOT_SIZE" = "$EXPECT_SIZE" ] || { echo "  大小不符！"; exit 1; }

if MSYS_NO_PATHCONV=1 adb shell "command -v md5sum" >/dev/null 2>&1; then
  GOT_MD5=$(MSYS_NO_PATHCONV=1 adb shell "md5sum '$DST'" | tr -d '\r' | cut -d' ' -f1)
  echo "   设备上 md5=$GOT_MD5"
  [ "$GOT_MD5" = "$EXPECT_MD5" ] || { echo "  md5 不符！"; exit 1; }
else
  echo "   (设备无 md5sum，跳过；大小已对上即可)"
fi

echo
echo "投放完成。现在去 APP 里点创建 Android 12 实例 → 触发下载 →"
echo "run() 的 verifyDownloadedFile 会直接放行并本地解压，不再走网络。"
echo "模块日志可看：$DIR/../../vpgcrack/"
