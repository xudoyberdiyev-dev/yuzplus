import { useEffect, useState } from "react";
import { clearFailures, failures, pending, subscribe, syncFlags } from "./queue";
import type { Queued } from "./queue-core";

/** Oflayn navbat holati: navbatdagi amallar soni va server rad etganlari. */
export function useQueueInfo() {
  const [count, setCount] = useState(0);
  const [items, setItems] = useState<Queued[]>([]);
  const [failed, setFailed] = useState(failures());
  const [flags, setFlags] = useState(syncFlags());
  useEffect(() => {
    const update = () => {
      void pending().then((q) => {
        setCount(q.length);
        setItems(q);
      });
      setFailed([...failures()]);
      setFlags(syncFlags());
    };
    update();
    return subscribe(update);
  }, []);
  return { count, items, failed, dismiss: clearFailures, flushing: flags.flushing, offline: flags.offline };
}
