package drt.client.components

import drt.client.components.FlightComponents.SplitsDataQuality.{ HistoricalCarrierData, TrustedCarrierData }
import drt.shared.{ FeatureFlags, ViaFlightSplits }
import uk.gov.homeoffice.drt.arrivals.{ ApiFlightWithSplits, Passengers, Splits }
import uk.gov.homeoffice.drt.ports.SplitRatiosNs.SplitSources._
import uk.gov.homeoffice.drt.ports._
import utest._

object ViaFlightSplitsTest extends TestSuite {
  private val sourceOrder: List[FeedSource] = List(LiveFeedSource, ApiFeedSource)
  private val api = Splits(
    Set(
      ApiPaxTypeAndQueueCount(PaxTypes.EeaMachineReadable, Queues.EGate, 44, None, None),
      ApiPaxTypeAndQueueCount(PaxTypes.VisaNational, Queues.NonEeaDesk, 44, None, None)
    ),
    ApiSplitsWithHistoricalEGateAndFTPercentages,
    None
  )
  private val historic = api.copy(
    source = Historical,
    splits = Set(ApiPaxTypeAndQueueCount(PaxTypes.VisaNational, Queues.NonEeaDesk, 100, None, None))
  )
  private val arrival = ArrivalGenerator.arrival(
    iata = "ET0728",
    schDt = "2026-01-07T08:20Z",
    origin = PortCode("ADD"),
    previousPort = Some(PortCode("GVA")),
    totalPax = Some(98),
    feedSource = LiveFeedSource
  )
  private val flight = ApiFlightWithSplits(arrival, Set(api, historic))

  override def tests: Tests = Tests {
    test("flag defaults off when reading an older feature-flags response") {
      val flags = upickle.default.read[FeatureFlags](
        """{"useApiPaxNos":false,"displayWaitTimesToggle":false,"displayRedListInfo":false,"enableShiftPlanningChange":false,"enableStaffingPageWarnings":false}"""
      )
      assert(!flags.enableViaFlightSplits)
      assert(flags.viaMinApiCoveragePercent.isEmpty)
    }

    test("enabled VIA flights use API ratios and carrier quality labels") {
      val counts = ViaFlightSplits.paxPerQueue(flight, sourceOrder, enabled = true)
      val quality = FlightComponents.splitsDataQuality(flight, enableViaFlightSplits = true)
      assert(counts.contains(Map(Queues.EGate -> 49, Queues.NonEeaDesk -> 49)))
      assert(quality.contains(TrustedCarrierData))
    }

    test("disabled VIA flights retain historical counts and labels") {
      val counts = ViaFlightSplits.paxPerQueue(flight, sourceOrder, enabled = false)
      val quality = FlightComponents.splitsDataQuality(flight)
      assert(counts.contains(Map(Queues.NonEeaDesk -> 98)))
      assert(quality.contains(HistoricalCarrierData))
    }

    test("configured cutoff selects the same fallback for queue counts and the quality label") {
      val counts = ViaFlightSplits.paxPerQueue(flight, sourceOrder, enabled = true, Some(90))
      val quality = FlightComponents.splitsDataQuality(flight, enableViaFlightSplits = true, Some(90))
      assert(counts.contains(Map(Queues.NonEeaDesk -> 98)))
      assert(quality.contains(HistoricalCarrierData))
    }

    test("non-VIA flights retain their existing selection when enabled") {
      val direct = flight.copy(apiFlight = arrival.copy(PreviousPort = None))
      assert(ViaFlightSplits.bestSplits(direct, enabled = true).contains(historic))
    }

    test("Arrivals queue counts exclude transfers before scaling to PCP passengers") {
      val mixed = api.copy(splits =
        api.splits + ApiPaxTypeAndQueueCount(PaxTypes.Transit, Queues.Transfer, 10, None, None)
      )
      val counts = ViaFlightSplits.paxPerQueue(
        flight.copy(splits = Set(mixed, historic)),
        sourceOrder,
        enabled = true
      )
      assert(counts.contains(Map(Queues.EGate -> 49, Queues.NonEeaDesk -> 49)))
    }

    test("small split buckets cannot produce negative counts or extra passengers") {
      val smallBuckets = Set(
        PaxTypes.EeaMachineReadable,
        PaxTypes.EeaNonMachineReadable,
        PaxTypes.NonVisaNational,
        PaxTypes.VisaNational,
        PaxTypes.B5JPlusNational,
        PaxTypes.GBRNational
      ).map(paxType => ApiPaxTypeAndQueueCount(paxType, Queues.EGate, 1, None, None))
      val smallApi = api.copy(splits = smallBuckets)
      val smallFlight = flight.copy(
        apiFlight = arrival.copy(PassengerSources =
          Map(LiveFeedSource ->
            Passengers(Some(9), None))
        ),
        splits = Set(smallApi)
      )
      val scaled = ViaFlightSplits.paxSplits(smallApi, 9)
      val queues = ViaFlightSplits.paxPerQueue(smallFlight, sourceOrder, enabled = true)

      assert(scaled.forall(_.paxCount >= 0))
      assert(queues.contains(Map(Queues.EGate -> 9)))
    }
  }
}
