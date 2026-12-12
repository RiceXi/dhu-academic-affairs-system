import assert from "node:assert/strict";
import test from "node:test";
import { retainAvailableRound } from "../src/roundSelection.ts";

test("keeps only a selected round that is still available", () => {
  assert.equal(retainAvailableRound("11", [{ id: 11 }, { id: 12 }]), "11");
  assert.equal(retainAvailableRound("11", [{ id: 12 }]), "");
  assert.equal(retainAvailableRound("9223372036854775807", [{ id: 9223372036854775807n }]),
    "9223372036854775807");
});
