#!/bin/sh
# 从 git 历史里彻底删除误提交的 CI 日志与临时分析产物。
#
# 用 filter-branch（不依赖 git-filter-repo，无需额外安装）。
# 只处理「从初始提交到现在一直存在」的文件，因此用 --index-filter + git rm --cached
# 对每个提交都删一遍即可，不会破坏其他文件的提交历史。

set -e

cd "$(dirname "$0")/.."

TARGETS="run_47053000581_logs.txt
run_47053137711_logs.txt
run_47053380434_logs.txt
run_47053811930_logs.txt"

# 拼成 git rm --cached 的参数部分
ARGS=""
for f in $TARGETS; do
    ARGS="$ARGS '$f'"
done

echo "将要从所有历史提交中移除:"
echo "$TARGETS"
echo

FILTER_BRANCH_SQUELCH_WARNING=1 git filter-branch -f --index-filter \
    "git rm --cached --ignore-unmatch --quiet $ARGS || true" \
    --prune-empty -- --all

echo
echo "清理引用与 reflog..."
rm -rf .git/refs/original
git reflog expire --expire=now --all
git gc --prune=now --aggressive

echo
echo "完成。当前历史中是否还残留:"
git log --all --oneline --name-only | grep -cE "run_[0-9]+_logs\.txt" || echo "0（已清空）"
