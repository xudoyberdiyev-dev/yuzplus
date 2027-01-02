#!/bin/bash
# Foydalanish: ci.sh run <branch>     -> CI ishga tushiradi, run id chiqaradi
#              ci.sh wait <run_id>    -> tugashini kutadi, joblar natijasi
#              ci.sh log <run_id>     -> yiqilgan joblar logi /tmp/ci-<job>.log ga, xatolar qisqa
R=repos/xudoyberdiyev-dev/${CI_REPO:-medix}
case "$1" in
 run) gh api -X POST $R/actions/workflows/ci.yml/dispatches -f ref="$2" >/dev/null; sleep 8
      gh api "$R/actions/runs?branch=$2&event=workflow_dispatch&per_page=1" --jq '.workflow_runs[0].id';;
 wait) while :; do s=$(gh api $R/actions/runs/$2 --jq '.status+" "+(.conclusion//"")'); [[ $s == completed* ]] && break; sleep 60; done
      echo "run $2: $s"; gh api $R/actions/runs/$2/jobs --jq '.jobs[]|"\(.id) \(.name): \(.conclusion)"';;
 log) for j in $(gh api $R/actions/runs/$2/jobs --jq '.jobs[]|select(.conclusion=="failure")|.id'); do
        gh api $R/actions/jobs/$j/logs > /tmp/ci-$j.log 2>&1; echo "== job $j (/tmp/ci-$j.log)"
        grep -E -A5 "FAILED|error:|Exception|mosmi|ERR_" /tmp/ci-$j.log | head -60; done;;
esac
