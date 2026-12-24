package services.crunch.workload

import controllers.ArrivalGenerator
import drt.shared.ViaFlightSplits
import services.crunch.CrunchTestLike
import services.graphstages.{ DynamicWorkloadCalculator, FlightFilter }
import uk.gov.homeoffice.drt.arrivals.{ ApiFlightWithSplits, FlightsWithSplits, Passengers, Splits }
import uk.gov.homeoffice.drt.ports.Queues.{ Open, QueueFallbacks }
import uk.gov.homeoffice.drt.ports.SplitRatiosNs.SplitSources._
import uk.gov.homeoffice.drt.ports.Terminals.T1
import uk.gov.homeoffice.drt.ports._
import uk.gov.homeoffice.drt.redlist.RedListUpdates

class ViaFlightWorkloadsSpec extends CrunchTestLike {
  private val sourceOrder: List[FeedSource] = List(LiveFeedSource, ApiFeedSource)
  private val apiCounts = Set(
    ApiPaxTypeAndQueueCount(PaxTypes.EeaMachineReadable, Queues.EGate, 44, None, None),
    ApiPaxTypeAndQueueCount(PaxTypes.VisaNational, Queues.NonEeaDesk, 44, None, None)
  )
  private val historic = Splits(
    Set(ApiPaxTypeAndQueueCount(PaxTypes.VisaNational, Queues.NonEeaDesk, 100, None, None)),
    Historical,
    None
  )

  Seq(
    ("enabled VIA", Some(PortCode("GVA")), true, 0, Map(Queues.EGate -> 49, Queues.NonEeaDesk -> 49)),
    ("enabled VIA with transfers", Some(PortCode("GVA")), true, 10, Map(Queues.EGate -> 49, Queues.NonEeaDesk -> 49)),
    ("disabled VIA", Some(PortCode("GVA")), false, 0, Map(Queues.NonEeaDesk -> 98)),
    ("non-VIA", None, true, 0, Map(Queues.NonEeaDesk -> 98)),
    ("PreviousPort equal to Origin", Some(PortCode("ADD")), true, 0, Map(Queues.NonEeaDesk -> 98))
  ).foreach { case (description, previousPort, enabled, transferPax, expected) =>
    s"Passenger loads agree with the arrivals table for $description" in {
      val arrival = ArrivalGenerator.arrival(
        iata = "ET0728",
        schDt = "2026-01-07T08:20Z",
        origin = PortCode("ADD"),
        previousPort = previousPort,
        totalPax = Some(98),
        feedSource = LiveFeedSource
      )
      val counts = if (transferPax > 0)
        apiCounts + ApiPaxTypeAndQueueCount(PaxTypes.Transit, Queues.Transfer, transferPax, None, None)
      else apiCounts
      val api = Splits(counts, ApiSplitsWithHistoricalEGateAndFTPercentages, None)
      val flight = ApiFlightWithSplits(arrival, Set(api, historic))
      val queueCounts = workloads(flight, enabled)

      queueCounts mustEqual expected
      ViaFlightSplits.paxPerQueue(flight, sourceOrder, enabled) must beSome(expected)
      queueCounts.values.sum mustEqual 98
    }
  }

  "VIA rounding must not create extra workload passengers for six small buckets" in {
    val arrival = ArrivalGenerator.arrival(
      iata = "ET0728",
      schDt = "2026-01-07T08:20Z",
      origin = PortCode("ADD"),
      previousPort = Some(PortCode("GVA")),
      totalPax = Some(9),
      feedSource = LiveFeedSource
    )
    val counts = Set(
      PaxTypes.EeaMachineReadable,
      PaxTypes.EeaNonMachineReadable,
      PaxTypes.NonVisaNational,
      PaxTypes.VisaNational,
      PaxTypes.B5JPlusNational,
      PaxTypes.GBRNational
    ).map(paxType => ApiPaxTypeAndQueueCount(paxType, Queues.EGate, 1, None, None))
    val flight = ApiFlightWithSplits(arrival, Set(Splits(counts, ApiSplitsWithHistoricalEGateAndFTPercentages, None)))

    workloads(flight, enabled = true) mustEqual Map(Queues.EGate -> 9)
    ViaFlightSplits.paxPerQueue(flight, sourceOrder, enabled = true) must beSome(Map(Queues.EGate -> 9))
  }

  "An 80% cutoff keeps Arrivals and workloads aligned for both historic fallback and API" in {
    val arrival = ArrivalGenerator.arrival(
      iata = "ET0728",
      schDt = "2026-01-07T08:20Z",
      origin = PortCode("ADD"),
      previousPort = Some(PortCode("GVA")),
      totalPax = Some(300),
      feedSource = LiveFeedSource
    )
    val api = Splits(apiCounts, ApiSplitsWithHistoricalEGateAndFTPercentages, None)
    val historicWithTransfers = historic.copy(splits =
      Set(
        ApiPaxTypeAndQueueCount(PaxTypes.EeaMachineReadable, Queues.EGate, 60, None, None),
        ApiPaxTypeAndQueueCount(PaxTypes.VisaNational, Queues.NonEeaDesk, 40, None, None),
        ApiPaxTypeAndQueueCount(PaxTypes.Transit, Queues.Transfer, 100, None, None)
      )
    )
    val flight = ApiFlightWithSplits(arrival, Set(api, historicWithTransfers))
    val smaller = flight.copy(apiFlight =
      arrival.copy(
        PassengerSources = Map(LiveFeedSource -> Passengers(Some(98), None))
      )
    )
    val cutoff = Some(80)
    val historicCounts = Map(Queues.EGate -> 180, Queues.NonEeaDesk -> 120)
    val acceptedApiCounts = Map(Queues.EGate -> 49, Queues.NonEeaDesk -> 49)

    workloads(flight, enabled = true, cutoff) mustEqual historicCounts
    ViaFlightSplits.paxPerQueue(flight, sourceOrder, enabled = true, cutoff) must beSome(historicCounts)
    workloads(smaller, enabled = true, cutoff) mustEqual acceptedApiCounts
    ViaFlightSplits.paxPerQueue(smaller, sourceOrder, enabled = true, cutoff) must beSome(acceptedApiCounts)

    val legacyCounts = Map(Queues.EGate -> 240, Queues.NonEeaDesk -> 60)
    workloads(flight, enabled = false, cutoff) mustEqual legacyCounts
    workloads(flight.copy(splits = Set(historicWithTransfers)), enabled = true) mustEqual legacyCounts
  }

  private def workloads(
      flight: ApiFlightWithSplits,
      enabled: Boolean,
      coverage: Option[Int] = None
  ): Map[Queues.Queue, Int] = {
    val calculator = DynamicWorkloadCalculator(
      terminalProcTimes = Map(T1 -> Map.empty[PaxTypeAndQueue, Double]),
      fallbacks = QueueFallbacks((_, _) => Seq(Queues.EGate, Queues.NonEeaDesk)),
      flightHasWorkload = FlightFilter.regular(List(T1)),
      fallbackProcessingTime = 1d,
      uniqueFlights = identity,
      enableViaFlightSplits = enabled,
      viaMinApiCoveragePercent = coverage
    )
    val loads = calculator.flightLoadMinutes(
      flight.apiFlight.pcpRange(sourceOrder),
      FlightsWithSplits(Seq(flight)),
      RedListUpdates.empty,
      _ => (_, _) => Open,
      sourceOrder,
      _ => None
    ).minutes
    loads.toSeq.groupBy(_._1.queue).map { case (queue, minutes) =>
      queue -> minutes.map(_._2.passengers.size).sum
    }
  }
}
