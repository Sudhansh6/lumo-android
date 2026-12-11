#!/usr/bin/env python3
"""Report Lumo case evidence from saved and candidate JUnit XML; never infer a phone pass."""
import argparse
from pathlib import Path
from xml.etree import ElementTree

CASES = {
    "Whole invented day: next action, active trip and stale Home card": [
        "DayToDayReplayTest.unrelatedItemsDoNotKeepAStaleCardOrStealTheNextAction",
    ],
    "Trip: date and source isolation, travel windows, explicit corrected premise": [
        "AskEvidenceSearchTest.explicitYearRejectsAnotherTripToTheSamePlace",
        "HomeAssemblyTest.anOldConfirmationUsesTheActualDepartureWindowAndNeverRidesToTheDestination",
        "AskConstraintPromptTest.streamedWirePreservesCorrectionPrecedenceAndSeparatesInstructionFromEvidence",
    ],
    "Commute: explicit destination and transport link payload, no booking": [
        "AppCuesTest.addressGivesDirectionsWithLeaveBy",
        "AskTravelTest.explicitPickupNeverReadsPhoneAndMapsIsAHandoffNotAnEstimate",
        "RideCompareTest.bookOpensTheServiceAtThisTrip",
    ],
    "Mail and returns: source-backed facts, excludes refunded/cancelled lookalikes": [
        "AskAuthoredHomeDemoTest.askCanAuthorAReturnCardUsingExistingMailEvidence",
        "HomeAssemblyTest.returnMailIsAToDoWithItsDropOffAndRefund",
        "FocusLocalEvidenceTest.changesOutsideTheReviewedMailExcerptInvalidateItsCue",
    ],
    "Focus: no cross-scope evidence, independent notes, reviewed Agent edits": [
        "FocusSearchTest.includesTheCanonicalIndexIdWithoutAddingUnrelatedRows",
        "FocusJournalStoreTest.focusDocumentsDoNotMixWithHomeOrEachOtherAndReadingDoesNotCreateFiles",
        "AskAuthoredHomeDemoTest.askCreatesPreviewsRevisesAndUndoesARuleWithoutRebuild",
    ],
    "Home age cutoffs: exact boundary, cache, midnight, persisted policy": [
        "HomeSignalPolicyTest.homeExpiresOriginalEvidenceAtTheBoundaryWithoutDeletingIt",
        "LauncherMaintenanceDemoTest.cachedHomeFrameIsNotReplayedAtOrAfterItsExpiry",
        "LauncherMaintenanceDemoTest.sameLocalDayExpiresAcrossDstWithoutRefreshingTheAnswer",
        "LauncherMaintenanceDemoTest.sameLauncherUsesAgentEditAfterRestartAndSourceWake",
    ],
    "Reentry and coverage: failure survives restart, denied source cannot read": [
        "LauncherMaintenanceDemoTest.failedRepairStaysPendingAndARepeatedWakeCoalesces",
        "FocusConnectorRefreshTest.onlyPreviouslyAuthorizedSourcesCanStart",
    ],
    "Approved connector mappings: validated durable state and same-record fallback": [
        "AuthoredConnectorTest.approvalStoresOnlyAValidatedMappingForAnExistingSource",
        "AuthoredConnectorTest.repairedReaderPreservesExactRecordIdentityAcrossMarkupChanges",
        "AuthoredConnectorTest.rejectsCrossOriginAndAmbiguousRecordLinks",
    ],
    "Instance-specific cutoff: native app, web connector and mail account do not cross": [
        "HomeSignalPolicyTest.instanceOverridesAreIsolatedAcrossNativeWebAndEmailSources",
        "HomeSignalPolicyTest.agentResolvesPrivateSourceFromOriginalRequestAndUsesNormalPreviewApplyUndo",
        "HomeSignalPolicyTest.unknownOrAmbiguousSourcesNeverProduceAnEdit",
    ],
    "Exact handoff contract: one encoded destination, same live notice and indexed email": [
        "ItemHandoffTest.directionsPreserveOneEncodedDestination",
        "ItemHandoffTest.notificationExactOpenRejectsGenericOrUnsafeHandoffs",
        "ItemHandoffTest.emailTargetsResolveOnlyTheExactCurrentRecord",
    ],
    "Tap security: stale, hidden, changed or unauthorized evidence is not launched": [
        "LauncherCueGateTest.switchingBeforeDispatchCannotOpenThePreviousRowOrCancelTheNewTap",
        "LauncherCueGateTest.aGrantChangeBetweenIOAndMainPreventsTheHandoff",
        "FocusedNotificationTest.detailIsBoundToTheDisplayedSenderSourceTimeAndTextEvenAtTheSameTimestamp",
        "FocusedNotificationTest.nativeAuthenticationActionsStayWithProviderAndSecretsCannotReachReview",
    ],
}


def evidence(path):
    results = {}
    for file in sorted(path.glob("TEST-*.xml")):
        for test in ElementTree.parse(file).iter("testcase"):
            key = test.attrib["classname"].rsplit(".", 1)[-1] + "." + test.attrib["name"]
            state = "FAIL" if test.find("failure") is not None or test.find("error") is not None else (
                "skip" if test.find("skipped") is not None else "pass"
            )
            if key in results and results[key] != state:
                raise ValueError("Conflicting results for " + key)
            results[key] = state
    if not results:
        raise ValueError(f"No JUnit results in {path}")
    return results


def summarize(results, requirements):
    counts = {k: 0 for k in ("pass", "FAIL", "skip", "absent")}
    for key in requirements:
        counts[results.get(key, "absent")] += 1
    return ", ".join(f"{v} {k}" for k, v in counts.items() if v)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("results", type=Path)
    parser.add_argument("--baseline", type=Path, help="Optional archived JUnit result directory")
    parser.add_argument("--strict", action="store_true", help="Fail on skipped, absent or failed candidate requirements")
    args = parser.parse_args()
    candidate = evidence(args.results)
    baseline = evidence(args.baseline) if args.baseline else None
    print("Case | Candidate JVM" + (" | Previous JVM" if baseline else ""))
    print("--- | ---" + (" | ---" if baseline else ""))
    for case, requirements in CASES.items():
        print(f"{case} | {summarize(candidate, requirements)}"
              + (f" | {summarize(baseline, requirements)}" if baseline else ""))
    print("\nS9/install, real providers and Android launch UI: not measured by this report.")
    incomplete = sorted({key for requirements in CASES.values() for key in requirements if candidate.get(key) != "pass"})
    for key in incomplete:
        print(f"  {candidate.get(key, 'absent')}: {key}")
    return 1 if args.strict and incomplete else 0


if __name__ == "__main__":
    raise SystemExit(main())
