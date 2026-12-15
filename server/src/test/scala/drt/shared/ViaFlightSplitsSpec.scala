package drt.shared

import controllers.ArrivalGenerator
import org.specs2.mutable.Specification
import uk.gov.homeoffice.drt.arrivals.{ ApiFlightWithSplits, Passengers, Splits }
import uk.gov.homeoffice.drt.ports.SplitRatiosNs.SplitSources._
import uk.gov.homeoffice.drt.ports._

class ViaFlightSplitsSpec extends Specification {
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
  private val terminal = historic.copy(source = TerminalAverage)
  private val scenario = historic.copy(source = ScenarioSimulationSplits)
  private val arrival = ArrivalGenerator.arrival(
    iata = "ET0728",
    schDt = "2026-01-07T08:20Z",
    origin = PortCode("ADD"),
    previousPort = Some(PortCode("GVA")),
    totalPax = Some(98),
    feedSource = LiveFeedSource
  ).copy(PassengerSources =
    Map(
      LiveFeedSource -> Passengers(Some(98), Some(0)),
      ApiFeedSource -> Passengers(Some(88), Some(0))
    )
  )
  private val flight = ApiFlightWithSplits(arrival, Set(api, historic, terminal))

  "VIA split selection" should {
    "preserve existing behaviour when disabled" in {
      ViaFlightSplits.hasValidApi(flight, enabled = false) must beFalse
      ViaFlightSplits.bestSplits(flight, enabled = false) must beSome(historic)
    }

    "accept incomplete API and apply its distribution to the live passenger total" in {
      ViaFlightSplits.hasValidApi(flight, enabled = true) must beTrue
      ViaFlightSplits.bestSplits(flight, enabled = true) must beSome(api)
      ViaFlightSplits.paxPerQueue(flight, sourceOrder, enabled = true) must
        beSome(Map(Queues.EGate -> 49, Queues.NonEeaDesk -> 49))
      flight.apiFlight.bestPcpPaxEstimate(sourceOrder) must beSome(98)
    }

    "apply an inclusive cutoff to non-transfer API and live counts" in {
      val counts = Set(
        ApiPaxTypeAndQueueCount(PaxTypes.EeaMachineReadable, Queues.EGate, 80, None, None),
        ApiPaxTypeAndQueueCount(PaxTypes.Transit, Queues.Transfer, 30, None, None)
      )
      val candidate = flight.copy(
        apiFlight = arrival.copy(PassengerSources = Map(LiveFeedSource -> Passengers(Some(120), Some(20)))),
        splits = Set(api.copy(splits = counts), historic)
      )
      ViaFlightSplits.bestSplits(candidate, enabled = true, Some(80)) must beSome(api.copy(splits = counts))
      ViaFlightSplits.bestSplits(candidate, enabled = true, Some(81)) must beSome(historic)
    }

    "fall back when a configured cutoff cannot be checked against positive live PCP" in {
      val noLive = flight.copy(apiFlight =
        arrival.copy(
          PassengerSources = Map(ApiFeedSource -> Passengers(Some(88), None))
        )
      )
      val zeroLivePcp = noLive.copy(apiFlight =
        noLive.apiFlight.copy(
          PassengerSources = noLive.apiFlight.PassengerSources + (LiveFeedSource -> Passengers(Some(5), Some(5)))
        )
      )
      ViaFlightSplits.bestSplits(noLive, enabled = true, Some(80)) must beSome(historic)
      ViaFlightSplits.bestSplits(zeroLivePcp, enabled = true, Some(80)) must beSome(historic)
      ViaFlightSplits.bestSplits(noLive, enabled = true) must beSome(api)
    }

    "preserve non-VIA behaviour even when enabled" in {
      val direct = flight.copy(apiFlight = arrival.copy(PreviousPort = None))
      ViaFlightSplits.hasValidApi(direct, enabled = true) must beFalse
      ViaFlightSplits.bestSplits(direct, enabled = true) must beSome(historic)
    }

    "not treat PreviousPort equal to Origin as a VIA flight" in {
      val direct = flight.copy(apiFlight = arrival.copy(PreviousPort = Some(arrival.Origin)))
      ViaFlightSplits.enabledFor(direct, enabled = true) must beFalse
      ViaFlightSplits.bestSplits(direct, enabled = true) must beSome(historic)
    }

    "use historic splits when no API was received" in {
      val withoutApi = flight.copy(splits = Set(historic, terminal))
      ViaFlightSplits.hasValidApi(withoutApi, enabled = true) must beFalse
      ViaFlightSplits.bestSplits(withoutApi, enabled = true) must beSome(historic)
    }

    "use terminal averages when neither API nor historic splits are available" in {
      ViaFlightSplits.bestSplits(flight.copy(splits = Set(terminal)), enabled = true) must beSome(terminal)
    }

    "return no splits when no source is available" in {
      ViaFlightSplits.bestSplits(flight.copy(splits = Set.empty), enabled = true) must beNone
    }

    "retain scenario precedence over historic splits when API is unusable" in {
      ViaFlightSplits.bestSplits(flight.copy(splits = Set(scenario, historic, terminal)), enabled = true) must
        beSome(scenario)
    }

    "exclude transfer passengers from the API ratio denominator" in {
      val mixed = api.copy(splits =
        api.splits + ApiPaxTypeAndQueueCount(PaxTypes.Transit, Queues.Transfer, 10, None, None)
      )
      ViaFlightSplits.paxPerQueue(flight.copy(splits = Set(mixed)), sourceOrder, enabled = true) must
        beSome(Map(Queues.EGate -> 49, Queues.NonEeaDesk -> 49))
    }

    "scale to live PCP passengers rather than total passengers including transfers" in {
      val withTransfers = flight.copy(apiFlight =
        arrival.copy(PassengerSources =
          arrival.PassengerSources.updated(LiveFeedSource, Passengers(Some(108), Some(10)))
        )
      )
      ViaFlightSplits.paxPerQueue(withTransfers, sourceOrder, enabled = true) must
        beSome(Map(Queues.EGate -> 49, Queues.NonEeaDesk -> 49))
    }

    "conserve totals and produce nonnegative whole counts when rounding many small buckets" in {
      val smallBuckets = Set(
        PaxTypes.EeaMachineReadable,
        PaxTypes.EeaNonMachineReadable,
        PaxTypes.NonVisaNational,
        PaxTypes.VisaNational,
        PaxTypes.B5JPlusNational,
        PaxTypes.GBRNational
      ).map(paxType => ApiPaxTypeAndQueueCount(paxType, Queues.EGate, 1, None, None))
      val smallSplits = api.copy(splits = smallBuckets)

      (0 to 100).forall { total =>
        val counts = ViaFlightSplits.paxSplits(smallSplits, total).toSeq.map(_.paxCount)
        counts.sum == total && counts.forall(count => count >= 0 && count == count.toInt) &&
        counts.max - counts.min <= 1
      } must beTrue
    }

  }

  Seq(
    "zero passengers" -> Set(ApiPaxTypeAndQueueCount(PaxTypes.VisaNational, Queues.NonEeaDesk, 0, None, None)),
    "only transit passengers" -> Set(ApiPaxTypeAndQueueCount(PaxTypes.Transit, Queues.Transfer, 88, None, None))
  ).foreach { case (description, counts) =>
    s"reject API with $description, including without live counts and in simulations" in {
      val noLive = arrival.copy(
        FeedSources = Set(ScenarioSimulationSource),
        PassengerSources = Map.empty
      )
      val invalid = ApiFlightWithSplits(noLive, Set(api.copy(splits = counts), scenario, historic))
      ViaFlightSplits.hasValidApi(invalid, enabled = true) must beFalse
      ViaFlightSplits.bestSplits(invalid, enabled = true) must beSome(scenario)
    }
  }
}
