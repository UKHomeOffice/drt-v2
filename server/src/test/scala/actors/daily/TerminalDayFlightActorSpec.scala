package actors.daily

import org.apache.pekko.actor.ActorRef
import org.apache.pekko.pattern.ask
import org.apache.pekko.testkit.TestProbe
import controllers.ArrivalGenerator.arrivalForDayAndTerminal
import drt.shared.FlightsApi.RemoveSplits
import services.crunch.CrunchTestLike
import uk.gov.homeoffice.drt.actor.commands.Commands.GetState
import uk.gov.homeoffice.drt.actor.commands.TerminalUpdateRequest
import uk.gov.homeoffice.drt.arrivals._
import uk.gov.homeoffice.drt.ports.{ ApiPaxTypeAndQueueCount, LiveFeedSource, PaxTypes, PortCode }
import uk.gov.homeoffice.drt.ports.Queues.{ EeaDesk, Queue, Transfer }
import uk.gov.homeoffice.drt.ports.SplitRatiosNs.SplitSources.{
  ApiSplitsWithHistoricalEGateAndFTPercentages,
  Historical
}
import uk.gov.homeoffice.drt.ports.Terminals.{ T1, T2, Terminal }
import uk.gov.homeoffice.drt.time.{ SDate, SDateLike, UtcDate }

import scala.concurrent.duration._
import scala.concurrent.{ Await, Future }

class TerminalDayFlightActorSpec extends CrunchTestLike {
  val terminal: Terminal = T1
  val queue: Queue = EeaDesk

  val date: SDateLike = SDate("2020-01-01")
  val myNow: () => SDateLike = () => date

  "Given a terminal-day flight actor for a day which does not have any data" >> {

    "When I send a flight to persist which lies within the day, and then ask for its state I should see the flight" >> {
      val arrival = arrivalForDayAndTerminal(date).toArrival(LiveFeedSource)
      val flightsWithSplits = ArrivalsDiff(List(arrival), List())

      val terminalDayActor: ActorRef = actorForTerminalAndDate(terminal, date.toUtcDate)

      val eventual = sendFlightsToDay(flightsWithSplits, terminalDayActor)
      val result = Await.result(eventual, 2.second)

      result === FlightsWithSplits(Map(arrival.unique ->
        ApiFlightWithSplits(arrival, Set(), lastUpdated = Option(myNow().millisSinceEpoch))))
    }

    "When I send a flight which lies outside the day, and then ask for its state I should see None" >> {
      val otherDate = SDate("2020-01-02T00:00")
      val arrival = arrivalForDayAndTerminal(otherDate).toArrival(LiveFeedSource)
      val flightsWithSplits = ArrivalsDiff(List(arrival), List())

      val terminalDayActor: ActorRef = actorForTerminalAndDate(terminal, date.toUtcDate)

      val eventual = sendFlightsToDay(flightsWithSplits, terminalDayActor)
      val result = Await.result(eventual, 1.second)

      result === FlightsWithSplits.empty
    }

    "When I send flights to persist which lie both inside and outside the day, " +
      "and then ask for its state I should see only the flights inside the actor's day" >> {
        val otherDate = SDate("2020-01-02T00:00")
        val inside = arrivalForDayAndTerminal(date).toArrival(LiveFeedSource)
        val outside = arrivalForDayAndTerminal(otherDate).toArrival(LiveFeedSource)
        val flightsWithSplits = ArrivalsDiff(List(inside, outside), List())

        val terminalDayActor: ActorRef = actorForTerminalAndDate(terminal, date.toUtcDate)

        val eventual = sendFlightsToDay(flightsWithSplits, terminalDayActor)
        val result = Await.result(eventual, 1.second)
        val expected = FlightsWithSplits(Map(inside.unique ->
          ApiFlightWithSplits(inside, Set(), lastUpdated = Option(myNow().millisSinceEpoch))))

        result === expected
      }

    "When I send flights to persist for the right and wrong terminal " +
      "and then ask for its state I should see only the flights for the correct terminal" >> {

        val correctTerminal = arrivalForDayAndTerminal(date, T1).toArrival(LiveFeedSource)
        val wrongTerminal = arrivalForDayAndTerminal(date, T2).toArrival(LiveFeedSource)

        val flightsWithSplits = ArrivalsDiff(List(correctTerminal, wrongTerminal), List())

        val terminalDayActor: ActorRef = actorForTerminalAndDate(terminal, date.toUtcDate)

        val eventual = sendFlightsToDay(flightsWithSplits, terminalDayActor)
        val result = Await.result(eventual, 1.second)
        val expected = FlightsWithSplits(Map(correctTerminal.unique ->
          ApiFlightWithSplits(correctTerminal, Set(), lastUpdated = Option(myNow().millisSinceEpoch))))

        result === expected
      }
  }

  "Given a TerminalDayFlightActor with a flight" >> {
    Seq(
      ("enabled VIA", Some(PortCode("GVA")), true, true),
      ("disabled VIA", Some(PortCode("GVA")), false, false),
      ("non-VIA", None, true, false)
    ).foreach { case (description, previousPort, enabled, shouldRecalculate) =>
      s"schedule historic-split passenger load recalculation only for $description when needed" >> {
        val actor = actorForTerminalAndDate(terminal, date.toUtcDate, enableViaFlightSplits = enabled)
        val arrival = arrivalForDayAndTerminal(date, terminal).toArrival(LiveFeedSource).copy(
          Origin = PortCode("ADD"),
          PreviousPort = previousPort,
          PcpTime = Some(date.millisSinceEpoch),
          PassengerSources = Map(LiveFeedSource -> Passengers(Some(98), Some(0)))
        )
        Await.result(actor.ask(ArrivalsDiff(Seq(arrival), Seq.empty)), 2.seconds)

        val updates = Await.result(
          actor.ask(SplitsForArrivals(Map(arrival.unique -> Set(Splits(Set.empty, Historical, None)))))
            .mapTo[Set[TerminalUpdateRequest]],
          2.seconds
        )

        val expected = if (shouldRecalculate) Set(TerminalUpdateRequest(terminal, date.toLocalDate)) else Set.empty
        updates mustEqual expected

        val allTransfer = Splits(
          Set(ApiPaxTypeAndQueueCount(PaxTypes.Transit, Transfer, 98, None, None)),
          Historical,
          None
        )
        val replacementUpdates = Await.result(
          actor.ask(SplitsForArrivals(Map(arrival.unique -> Set(allTransfer)))).mapTo[Set[TerminalUpdateRequest]],
          2.seconds
        )
        replacementUpdates mustEqual expected
      }
    }

    Seq(300 -> true, 98 -> false).foreach { case (livePax, shouldRecalculate) =>
      s"request a workload refresh for late history only if it becomes the selected split ($livePax live PCP)" >> {
        val actor = actorForTerminalAndDate(
          terminal,
          date.toUtcDate,
          enableViaFlightSplits = true,
          viaMinApiCoveragePercent = Some(80)
        )
        val arrival = arrivalForDayAndTerminal(date, terminal).toArrival(LiveFeedSource).copy(
          Origin = PortCode("ADD"),
          PreviousPort = Some(PortCode("GVA")),
          PcpTime = Some(date.millisSinceEpoch),
          PassengerSources = Map(LiveFeedSource -> Passengers(Some(livePax), Some(0)))
        )
        val api = Splits(
          Set(ApiPaxTypeAndQueueCount(PaxTypes.EeaMachineReadable, EeaDesk, 88, None, None)),
          ApiSplitsWithHistoricalEGateAndFTPercentages,
          None
        )
        Await.result(actor.ask(ArrivalsDiff(Seq(arrival), Seq.empty)), 2.seconds)
        Await.result(actor.ask(SplitsForArrivals(Map(arrival.unique -> Set(api)))), 2.seconds)

        val updates = Await.result(
          actor.ask(SplitsForArrivals(Map(arrival.unique -> Set(api.copy(source = Historical)))))
            .mapTo[Set[TerminalUpdateRequest]],
          2.seconds
        )
        val expected = if (shouldRecalculate) Set(TerminalUpdateRequest(terminal, date.toLocalDate)) else Set.empty
        updates mustEqual expected
      }
    }

    "include PreviousPort in automatic historic split requests" >> {
      val requests = TestProbe()
      val actor = actorForTerminalAndDate(terminal, date.toUtcDate, Some(requests.ref))
      val arrival = arrivalForDayAndTerminal(date, terminal).toArrival(LiveFeedSource).copy(
        Origin = PortCode("ADD"),
        PreviousPort = Some(PortCode("GVA"))
      )

      Await.result(actor.ask(ArrivalsDiff(Seq(arrival), Seq.empty)), 2.seconds)

      requests.expectMsgType[Iterable[(UniqueArrival, Option[PortCode])]].toSet mustEqual
        Set((arrival.unique, arrival.PreviousPort))
    }

    "When I send it a message to remove splits" >> {
      "I should see that the flight no longer has splits" >> {
        val terminalDayActor: ActorRef = actorForTerminalAndDate(terminal, date.toUtcDate)
        val arrival = arrivalForDayAndTerminal(date, terminal).toArrival(LiveFeedSource)
        val splits = Set(Splits(Set(), Historical, None))
        val eventualFlights = terminalDayActor.ask(ArrivalsDiff(Seq(arrival), Seq())).flatMap { _ =>
          terminalDayActor.ask(SplitsForArrivals(Map(arrival.unique -> splits))).flatMap { _ =>
            terminalDayActor.ask(RemoveSplits).flatMap { _ =>
              terminalDayActor.ask(GetState).map {
                case FlightsWithSplits(flights) =>
                  flights
              }
            }
          }
        }

        val expectedWithNoSplits = ApiFlightWithSplits(arrival, Set(), lastUpdated = Option(myNow().millisSinceEpoch))

        Await.result(eventualFlights, 1.second).values.toSet === Set(expectedWithNoSplits)
      }
    }
  }

  private def sendFlightsToDay(
      flights: ArrivalsDiff,
      actor: ActorRef
  ): Future[FlightsWithSplits] = {
    actor.ask(flights).flatMap { _ =>
      actor.ask(GetState).mapTo[FlightsWithSplits]
    }
  }

  private def actorForTerminalAndDate(
      terminal: Terminal,
      date: UtcDate,
      requestHistoricSplitsActor: Option[ActorRef] = None,
      enableViaFlightSplits: Boolean = false,
      viaMinApiCoveragePercent: Option[Int] = None
  ): ActorRef = {
    system.actorOf(TerminalDayFlightActor.propsWithRemovalsCutoff(
      terminal,
      date,
      () => SDate(date),
      None,
      paxFeedSourceOrder,
      None,
      requestHistoricSplitsActor,
      None,
      None,
      enableViaFlightSplits,
      viaMinApiCoveragePercent
    ))
  }
}
