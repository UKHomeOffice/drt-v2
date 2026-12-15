package drt.shared

import uk.gov.homeoffice.drt.arrivals.{ ApiFlightWithSplits, Splits }
import uk.gov.homeoffice.drt.ports.Queues.Queue
import uk.gov.homeoffice.drt.ports.SplitRatiosNs.SplitSources.ApiSplitsWithHistoricalEGateAndFTPercentages
import uk.gov.homeoffice.drt.ports.{ ApiPaxTypeAndQueueCount, FeedSource, LiveFeedSource, PaxTypeAndQueue, Queues }
import uk.gov.homeoffice.drt.splits.ApiSplitsToSplitRatio

object ViaFlightSplits {
  def enabledFor(flight: ApiFlightWithSplits, enabled: Boolean): Boolean =
    enabled && flight.apiFlight.PreviousPort.exists(_ != flight.apiFlight.Origin)

  def hasValidApi(flight: ApiFlightWithSplits, enabled: Boolean, minApiCoveragePercent: Option[Int] = None): Boolean =
    if (enabledFor(flight, enabled)) validApiSplits(flight, minApiCoveragePercent).nonEmpty else flight.hasValidApi

  def useSharedRatios(
      flight: ApiFlightWithSplits,
      splits: Splits,
      enabled: Boolean,
      minApiCoveragePercent: Option[Int]
  ): Boolean =
    enabledFor(flight, enabled) &&
      (minApiCoveragePercent.isDefined || splits.source == ApiSplitsWithHistoricalEGateAndFTPercentages)

  def bestSplits(
      flight: ApiFlightWithSplits,
      enabled: Boolean,
      minApiCoveragePercent: Option[Int] = None
  ): Option[Splits] =
    if (enabledFor(flight, enabled))
      validApiSplits(flight, minApiCoveragePercent).orElse {
        flight.copy(splits =
          flight.splits.filterNot(_.source == ApiSplitsWithHistoricalEGateAndFTPercentages)
        ).bestSplits
      }
    else flight.bestSplits

  def paxPerQueue(
      flight: ApiFlightWithSplits,
      sourceOrder: List[FeedSource],
      enabled: Boolean,
      minApiCoveragePercent: Option[Int] = None
  ): Option[Map[Queue, Int]] =
    bestSplits(flight, enabled, minApiCoveragePercent)
      .map { splits =>
        if (useSharedRatios(flight, splits, enabled, minApiCoveragePercent)) {
          val totalPax = flight.apiFlight.bestPcpPaxEstimate(sourceOrder).getOrElse(0)
          val counts = paxSplits(splits, totalPax)
            .map(s => PaxTypeAndQueue(s.passengerType, s.queueType) -> s.paxCount.toInt)
            .toMap
          ApiSplitsToSplitRatio.queueTotals(counts)
        } else ApiSplitsToSplitRatio.flightPaxPerQueueUsingSplitsAsRatio(splits, flight, sourceOrder)
      }

  def paxSplits(splits: Splits, totalPax: Int): Set[ApiPaxTypeAndQueueCount] = {
    val nonTransfer = splits.splits.filterNot(_.queueType == Queues.Transfer)
    val splitsTotal = nonTransfer.toSeq.map(_.paxCount).sum
    if (splitsTotal > 0) {
      val quotas = nonTransfer.toSeq.map { split =>
        val exact = totalPax.toDouble * split.paxCount / splitsTotal
        val whole = math.floor(exact).toInt
        (split, whole, exact - whole)
      }
      val remainder = totalPax - quotas.map(_._2).sum
      // Distribute rounding remainders without creating negative passenger counts.
      quotas
        .sortBy { case (split, _, fraction) => (-fraction, split.queueType.toString, split.passengerType.toString) }
        .zipWithIndex
        .map { case ((split, whole, _), index) =>
          split.copy(paxCount = whole + (if (index < remainder) 1 else 0))
        }
        .toSet
    } else ApiSplitsToSplitRatio.applyPaxSplitsToFlightPax(splits, totalPax).splits
  }

  private def validApiSplits(flight: ApiFlightWithSplits, minApiCoveragePercent: Option[Int]): Option[Splits] =
    flight.splits.find { split =>
      val apiPcp = split.totalPax - split.transPax
      split.source == ApiSplitsWithHistoricalEGateAndFTPercentages && split.totalPax > 0 && apiPcp > 0 &&
      minApiCoveragePercent.forall { minimum =>
        flight.apiFlight.PassengerSources.get(LiveFeedSource).flatMap(_.getPcpPax)
          .exists(livePcp => livePcp > 0 && apiPcp.toLong * 100 >= livePcp.toLong * minimum)
      }
    }
}
