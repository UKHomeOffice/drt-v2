package actors

import actors.CrunchManagerActor._
import controllers.ArrivalGenerator
import org.apache.pekko.NotUsed
import org.apache.pekko.stream.scaladsl.Source
import org.apache.pekko.testkit.TestProbe
import services.crunch.{ CrunchTestLike, TestDefaults }
import uk.gov.homeoffice.drt.arrivals.{ ApiFlightWithSplits, Splits }
import uk.gov.homeoffice.drt.ports.SplitRatiosNs.SplitSources.Historical
import uk.gov.homeoffice.drt.ports.{ AirportConfig, LiveFeedSource, PortCode }
import uk.gov.homeoffice.drt.time.{ SDate, UtcDate }

import scala.concurrent.Await
import scala.concurrent.duration.DurationInt

class CrunchManagerActorSpec extends CrunchTestLike {
  private implicit val airportConfig: AirportConfig = TestDefaults.airportConfig
  private val date = SDate("2026-01-07").toUtcDate
  private val arrival = ArrivalGenerator.arrival(
    iata = "ET0728",
    schDt = "2026-01-07T08:20Z",
    origin = PortCode("ADD"),
    previousPort = Some(PortCode("GVA")),
    feedSource = LiveFeedSource
  )
  private val flight = ApiFlightWithSplits(arrival, Set.empty)
  private val historic = Splits(Set.empty, Historical, None)
  private val keys = Seq((arrival.unique, arrival.PreviousPort))

  private def provider(flights: Seq[ApiFlightWithSplits])
      : (UtcDate, UtcDate) => Source[(UtcDate, Seq[ApiFlightWithSplits]), NotUsed] =
    (_, _) => Source.single((date, flights))

  "Historic lookup selectors" should {
    "include PreviousPort for flights missing historic splits" in {
      val lookup = missingHistoricSplitsArrivalKeysForDate(provider(Seq(flight)))
      Await.result(lookup(date), 2.seconds) mustEqual keys
    }

    "include PreviousPort for historic splits recalculation" in {
      val lookup = historicSplitsArrivalKeysForDate(provider(Seq(flight.copy(splits = Set(historic)))))
      Await.result(lookup(date), 2.seconds) mustEqual keys
    }

    "continue to send plain arrival keys for historic passenger counts" in {
      val lookup = missingPaxArrivalKeysForDate(provider(Seq(flight.copy(
        apiFlight = arrival.copy(PassengerSources = Map.empty)
      ))))
      Await.result(lookup(date), 2.seconds) mustEqual Seq(arrival.unique)
    }

    "queue both tuple-based split lookups and plain passenger lookups" in {
      val withoutPax = flight.copy(apiFlight = arrival.copy(PassengerSources = Map.empty))
      val manager = system.actorOf(CrunchManagerActor.props(provider(Seq(withoutPax))))
      val splitsSubscriber = TestProbe()
      val paxSubscriber = TestProbe()
      manager ! AddQueueHistoricSplitsLookupSubscriber(splitsSubscriber.ref)
      manager ! AddQueueHistoricPaxLookupSubscriber(paxSubscriber.ref)
      manager ! LookupHistoricSplits(Set(arrival.Scheduled))
      manager ! LookupHistoricPaxNos(Set(arrival.Scheduled))

      splitsSubscriber.expectMsg(keys)
      paxSubscriber.expectMsg(Seq(arrival.unique))
      success
    }
  }
}
