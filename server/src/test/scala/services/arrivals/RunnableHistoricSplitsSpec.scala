package services.arrivals

import controllers.ArrivalGenerator
import manifests.passengers.BestAvailableManifest
import org.apache.pekko.Done
import org.apache.pekko.testkit.TestProbe
import services.crunch.VoyageManifestGenerator
import services.crunch.VoyageManifestGenerator.euPassport
import services.crunch.CrunchTestLike
import uk.gov.homeoffice.drt.arrivals.{ Splits, SplitsForArrivals, VoyageNumber }
import uk.gov.homeoffice.drt.models.{ ManifestLike, UniqueArrivalKey }
import uk.gov.homeoffice.drt.ports.SplitRatiosNs.SplitSources.Historical
import uk.gov.homeoffice.drt.ports.{ ApiPaxTypeAndQueueCount, LiveFeedSource, PaxTypes, PortCode, Queues }
import uk.gov.homeoffice.drt.time.SDateLike

import scala.concurrent.Future

class RunnableHistoricSplitsSpec extends CrunchTestLike {
  private val historic = Splits(
    Set(ApiPaxTypeAndQueueCount(PaxTypes.EeaMachineReadable, Queues.EGate, 10, None, None)),
    Historical,
    None
  )

  Seq(
    ("MAN", Some(PortCode("GVA")), true, "GVA"),
    ("MAN", Some(PortCode("MRS")), true, "MRS"),
    ("LHR", Some(PortCode("GVA")), true, "GVA"),
    ("MAN", Some(PortCode("GVA")), false, "ADD"),
    ("MAN", None, true, "ADD"),
    ("MAN", Some(PortCode("ADD")), true, "ADD")
  ).foreach { case (destination, previousPort, enabled, expectedDeparture) =>
    s"Historic split lookups use $expectedDeparture for $destination via $previousPort with the feature enabled=$enabled" in {
      val arrival = ArrivalGenerator.arrival(
        iata = "ET0728",
        schDt = "2026-01-07T08:20Z",
        origin = PortCode("ADD"),
        previousPort = previousPort,
        feedSource = LiveFeedSource
      )
      val manifest = BestAvailableManifest(VoyageManifestGenerator.manifestForArrival(arrival, List(euPassport)))
      val lookups = TestProbe()
      val persistence = TestProbe()
      val lookup: (PortCode, PortCode, VoyageNumber, SDateLike) => Future[(UniqueArrivalKey, Option[ManifestLike])] =
        (port, departure, voyage, scheduled) => {
          val key = UniqueArrivalKey(port, departure, voyage, scheduled)
          lookups.ref ! key
          Future.successful((key, Some(manifest)))
        }
      val (requests, killSwitch) = RunnableHistoricSplits(
        PortCode(destination),
        persistence.ref,
        (_, _) => historic,
        lookup,
        enableViaFlightSplits = enabled
      )

      try {
        requests ! Seq((arrival.unique, arrival.PreviousPort))
        val lookupKey = lookups.expectMsgType[UniqueArrivalKey]
        val persisted = persistence.expectMsgType[SplitsForArrivals]
        persistence.reply(Done)

        lookupKey.departurePort mustEqual PortCode(expectedDeparture)
        lookupKey.arrivalPort mustEqual PortCode(destination)
        lookupKey.voyageNumber mustEqual arrival.VoyageNumber
        lookupKey.scheduled.millisSinceEpoch mustEqual arrival.Scheduled
        persisted.splits mustEqual Map(arrival.unique -> Set(historic))
      } finally killSwitch.shutdown()
    }
  }
}
