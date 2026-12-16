package drt.client.components

import drt.client.services.ViewLive
import drt.shared.airportconfig.{ Test => TestAirport }
import drt.shared.api.WalkTimes
import drt.shared.redlist.{ DefaultDirectRedListFlight, NoIndirectRedListPax }
import japgolly.scalajs.react.ScalaComponent
import japgolly.scalajs.react.test.ReactTestUtils
import japgolly.scalajs.react.vdom.html_<^._
import uk.gov.homeoffice.drt.arrivals.ApiFlightWithSplits
import uk.gov.homeoffice.drt.auth.LoggedInUser
import uk.gov.homeoffice.drt.ports.LiveFeedSource
import uk.gov.homeoffice.drt.ports.Queues.EeaDesk
import uk.gov.homeoffice.drt.redlist.RedListUpdates
import utest._

object FlightTableRowTest extends TestSuite {
  def tests: Tests = Tests {
    test("updates PCP and queue data descriptions on the existing row") {
      val arrival = ArrivalGenerator.arrival(iata = "BA0001", totalPax = Some(42), feedSource = LiveFeedSource)
      val props = FlightTableRow.Props(
        flightWithSplits = ApiFlightWithSplits(arrival, Set.empty),
        codeShareFlightCodes = Seq.empty,
        originMapper = (origin, _, _) => <.span(origin.iata),
        splitsQueueOrder = Seq(EeaDesk),
        loggedInUser = LoggedInUser("test-user", "test-id", "", Set.empty),
        viewMode = ViewLive,
        hasTransfer = false,
        indirectRedListPax = NoIndirectRedListPax,
        directRedListFlight = DefaultDirectRedListFlight(isRedListOrigin = false),
        airportConfig = TestAirport.config,
        redListUpdates = RedListUpdates(Map.empty),
        includeIndirectRedListColumn = false,
        walkTimes = WalkTimes(Map.empty),
        flaggedNationalities = Set.empty,
        flaggedAgeGroups = Set.empty,
        showNumberOfVisaNationals = false,
        showHighlightedRows = false,
        showRequireAllSelected = false,
        maybeManifestSummary = None,
        paxFeedSourceOrder = List(LiveFeedSource),
        showHighLighted = false,
        hidePaxDataSourceDescription = true
      )

      val table = ScalaComponent.builder[Unit]("FlightTableRowTestTable")
        .initialState(true)
        .render_S(hideDescription =>
          <.table(<.tbody(FlightTableRow.component(props.copy(hidePaxDataSourceDescription = hideDescription))))
        )
        .build

      ReactTestUtils.withRenderedIntoDocument(table()) { mounted =>
        val row = mounted.getDOMNode.asMounted().asElement.querySelector("tr")
        assert(Option(row.querySelector(".pcp-icon-data-quality")).isDefined)
        assert(Option(row.querySelector(".icon-data-quality")).isDefined)

        mounted.setState(false)
        val descriptions = row.querySelectorAll(".data-quality-indicator")
        assert(descriptions.length == 2)
        assert(descriptions(0).textContent == "Port live data")
        assert(descriptions(1).textContent == "Terminal average data")
        assert(Option(row.querySelector(".pcp-icon-data-quality")).isEmpty)
        assert(Option(row.querySelector(".icon-data-quality")).isEmpty)

        mounted.setState(true)
        assert(Option(row.querySelector(".data-quality-indicator")).isEmpty)
        assert(Option(row.querySelector(".pcp-icon-data-quality")).isDefined)
        assert(Option(row.querySelector(".icon-data-quality")).isDefined)
      }
    }
  }
}
