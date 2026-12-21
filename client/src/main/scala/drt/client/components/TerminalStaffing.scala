package drt.client.components

import diode.UseValueEq
import diode.data.Pot
import drt.client.actions.Actions._
import drt.client.components.FixedPoints._
import drt.client.components.govuk.{ Button, ButtonProps }
import drt.client.logger.{ Logger, LoggerFactory }
import drt.client.modules.GoogleEventTracker
import drt.client.services.JSDateConversions._
import drt.client.services._
import drt.shared.CrunchApi.MillisSinceEpoch
import drt.shared._
import io.kinoplan.scalajs.react.material.ui.core.{ MuiGrid, MuiTypography }
import japgolly.scalajs.react.component.Scala.{ Component, Unmounted }
import japgolly.scalajs.react.vdom.html_<^._
import japgolly.scalajs.react.vdom.{ html_<^, TagOf }
import japgolly.scalajs.react.{ CtorType, _ }
import org.scalajs.dom.html.{ Anchor, Div, Table }
import org.scalajs.dom.raw.HTMLElement
import uk.gov.homeoffice.drt.auth.LoggedInUser
import uk.gov.homeoffice.drt.auth.Roles.FixedPointsEdit
import uk.gov.homeoffice.drt.ports.AirportConfig
import uk.gov.homeoffice.drt.ports.Terminals.Terminal
import uk.gov.homeoffice.drt.time.{ LocalDate, MilliDate, SDateLike }

import scala.collection.immutable.NumericRange
import scala.concurrent.duration.DurationInt
import scala.scalajs.js
import scala.util.Success

object TerminalStaffing {
  val log: Logger = LoggerFactory.getLogger(getClass.getName)

  case class Props(
      terminal: Terminal,
      dayOfShiftAssignmentsPot: Pot[ShiftAssignments],
      potFixedPoints: Pot[FixedPointAssignments],
      potStaffMovements: Pot[StaffMovements],
      removedStaffMovements: Set[String],
      airportConfig: AirportConfig,
      loggedInUser: LoggedInUser,
      viewMode: ViewMode
  ) extends UseValueEq

  class Backend() {
    def render(props: Props): VdomTagOf[Div] = <.div(
      props.dayOfShiftAssignmentsPot.render { legacyDayOfShiftAssignments =>
        props.potFixedPoints.render { fixedPoints =>
          props.potStaffMovements.render { movements =>
            val movementsForTheDay = movements
              .forDay(props.viewMode.localDate)(ld => SDate(ld))
              .filter(sm => !props.removedStaffMovements.contains(sm.uUID))
            <.div(
              MuiTypography(variant = "h2")(s"Staff movements"),
              MuiGrid(container = true, spacing = 2)(
                MuiGrid(item = true, xs = 12, md = 3)(
                  FixedPointsEditor(FixedPointsProps(
                    FixedPointAssignments(fixedPoints.forTerminal(props.terminal)),
                    props.airportConfig,
                    props.terminal,
                    props.loggedInUser
                  ))
                ),
                MuiGrid(item = true, xs = 12, md = 4)(
                  movementsEditor(movementsForTheDay, props.terminal)
                )
              ),
              MuiGrid(container = true, spacing = 2)(
                MuiGrid(item = true, xs = 12, md = 10)(
                  staffOverTheDay(
                    props.viewMode.localDate,
                    movementsForTheDay,
                    legacyDayOfShiftAssignments,
                    props.terminal
                  )
                )
              )
            )
          }
        }
      }
    )

    private def staffOverTheDay(
        localDate: LocalDate,
        movements: Seq[StaffMovement],
        dayOfStaffAssignments: ShiftAssignments,
        terminalName: Terminal
    ): VdomTagOf[Div] = {
      val terminalShifts = ShiftAssignments(dayOfStaffAssignments.forTerminal(terminalName))
      val staffWithShiftsAndMovementsAt = StaffMovements.terminalStaffAt(terminalShifts)(movements) _

      <.div(
        <.h3("Staff over the day"),
        staffingTableHourPerColumn(terminalName, daysWorthOf15Minutes(SDate(localDate)), staffWithShiftsAndMovementsAt)
      )
    }

    private def movementsEditor(movements: Seq[StaffMovement], terminalName: Terminal): VdomTagOf[Div] = {
      val terminalMovements = movements.filter(_.terminal == terminalName)
      <.div(
        ^.className := "staff-movements-list",
        <.h3("Movements"),
        movementsListTagMod(terminalMovements, terminalName)
      )
    }

    case class FixedPointsProps(
        fixedPoints: FixedPointAssignments,
        airportConfig: AirportConfig,
        terminal: Terminal,
        loggedInUser: LoggedInUser
    )

    case class FixedPointsState(text: String, originalValue: FixedPointAssignments, terminal: Terminal) {
      def isUpdated: Boolean = currentValue != originalValue

      def currentValue: FixedPointAssignments = {
        val withTerminalName = addTerminalNameAndDate(text, terminal)
        FixedPointAssignments(StaffAssignmentParser(withTerminalName).parsedAssignments.toList.collect {
          case Success(sa) => sa
        })
      }
    }

    private object FixedPointsEditor {
      val component: Component[FixedPointsProps, FixedPointsState, Unit, CtorType.Props] =
        ScalaComponent.builder[FixedPointsProps]("FixedPointsEditor")
          .initialStateFromProps { props =>
            FixedPointsState(
              StaffAssignmentHelper.fixedPointsFormat(props.fixedPoints),
              props.fixedPoints,
              props.terminal
            )
          }
          .renderPS((scope, props, state) => {
            val defaultExamples = Seq("Roving Officer, 00:00, 23:59, 1")
            val examples = if (props.airportConfig.fixedPointExamples.nonEmpty)
              props.airportConfig.fixedPointExamples
            else
              defaultExamples

            <.div(
              <.h3("Miscellaneous Staff"),
              if (props.loggedInUser.roles.contains(FixedPointsEdit)) {
                <.div(
                  <.p("One entry per line with values separated by commas, e.g.:"),
                  <.pre(<.div(examples.map(line => <.div(line)).toTagMod)),
                  <.label(
                    ^.`for` := "staffing-editor-textarea",
                    ^.className := "staffing-editor-label",
                    "Staffing Editor"
                  ),
                  <.textarea(
                    ^.id := "staffing-editor-textarea",
                    ^.defaultValue := state.text,
                    ^.className := "staffing-editor",
                    ^.onChange ==>
                      ((e: ReactEventFromInput) => {
                        val newRawFixedPoints = e.target.value
                        scope.modState(_.copy(text = newRawFixedPoints))
                      })
                  ),
                  Button(ButtonProps(
                    children = "Save changes",
                    variant = "primary",
                    size = "default",
                    className = "staffing-editor__save-button",
                    disabled = !state.isUpdated,
                    onClick = ((_: ReactEvent) => {
                      GoogleEventTracker.sendEvent(props.terminal.toString, "Save Fixed Points", "")
                      scope.modState(
                        _.copy(originalValue = state.currentValue),
                        Callback(SPACircuit.dispatch(SaveFixedPoints(state.currentValue, props.terminal)))
                      ).runNow()
                    }): js.Function1[ReactEvent, Unit]
                  ))
                )
              } else <.pre(state.text, ^.className := "staffing-editor")
            )
          }).build

      def apply(props: FixedPointsProps): Unmounted[FixedPointsProps, FixedPointsState, Unit] = component(props)
    }

    private def daysWorthOf15Minutes(startOfDay: SDateLike): NumericRange[Long] = {
      val timeMinPlusOneDay = startOfDay.addDays(1)
      startOfDay.millisSinceEpoch until timeMinPlusOneDay.millisSinceEpoch by (1.minute.toMillis * 15)
    }

    private def staffingTableHourPerColumn(
        terminalName: Terminal,
        daysWorthOf15Minutes: NumericRange[Long],
        staffWithShiftsAndMovements: (Terminal, SDateLike, MillisSinceEpoch => SDateLike) => Int
    ): VdomTagOf[Table] =
      <.table(
        ^.aria.label := "Staff over the day",
        ^.className := "table table-striped table-xcondensed table-sm",
        <.tbody(
          daysWorthOf15Minutes.grouped(16).flatMap {
            hoursWorthOf15Minutes =>
              Seq(
                <.tr(
                  ^.key := s"hr-${hoursWorthOf15Minutes.headOption.getOrElse("empty")}", {
                    hoursWorthOf15Minutes.map((t: Long) => {
                      val d = SDate(t)
                      val display = f"${d.getHours}%02d:${d.getMinutes}%02d"
                      <.th(^.key := t, display)
                    }).toTagMod
                  }
                ),
                <.tr(
                  ^.key := s"vr-${hoursWorthOf15Minutes.headOption.getOrElse("empty")}",
                  hoursWorthOf15Minutes.map(t => {
                    <.td(
                      ^.key := t,
                      s"${staffWithShiftsAndMovements(terminalName, SDate(t), JSDateConversions.longToSDateLocal)}"
                    )
                  }).toTagMod
                )
              )
          }.toTagMod
        )
      )
  }

  private def movementsListTagMod(terminalMovements: Seq[StaffMovement], terminalName: Terminal): TagOf[HTMLElement] = {
    if (terminalMovements.nonEmpty)
      <.ul(^.className := "list-unstyled", movementsLiElements(terminalMovements, terminalName).toTagMod)
    else
      <.p("No movements recorded")
  }

  private def movementsLiElements(terminalMovements: Seq[StaffMovement], terminalName: Terminal): Seq[TagMod] =
    sortedMovements(terminalMovements).map {
      case (_, movementPair) =>
        labelAndLink(terminalName, movementPair) match {
          case Some((label, link)) => <.li(link, " ", <.span(^.`class` := "movement-display", label))
          case None                => TagMod()
        }
    }

  private def sortedMovements(terminalMovements: Seq[StaffMovement]): Seq[(String, Seq[StaffMovement])] =
    terminalMovements
      .groupBy(_.uUID)
      .toSeq
      .sortBy {
        case (_, head :: _) => head.time.millisSinceEpoch
        case (_, _)         => 0L
      }

  private def labelAndLink(
      terminalName: Terminal,
      movementPair: Seq[StaffMovement]
  ): Option[(String, html_<^.VdomTagOf[Anchor])] =
    movementPair
      .toList
      .sortBy(_.time.millisSinceEpoch) match {
      case first :: second :: Nil =>
        Option(Tuple2(MovementDisplay.displayPair(first, second), removeLink(terminalName, first)))
      case mm :: Nil => Option(Tuple2(MovementDisplay.displaySingle(mm), removeLink(terminalName, mm)))
      case x         =>
        log.info(s"didn't get a pair: $x")
        None
    }

  private def removeLink(terminal: Terminal, movement: StaffMovement): VdomTagOf[Anchor] = {
    val remove: Callback = Callback {
      GoogleEventTracker.sendEvent(
        terminal.toString,
        "Remove Staff Movement",
        movement.copy(createdBy = None).toString
      )
      SPACircuit.dispatch(RemoveStaffMovements(movement.uUID))
    }

    <.a(
      Icon.remove,
      ^.key := movement.uUID,
      ^.tabIndex := 0,
      VdomAttr("role") := "button",
      VdomAttr("aria-label") := "Remove staff movement",
      ^.onClick --> remove,
      ^.onKeyDown ==>
        ((e: ReactKeyboardEvent) =>
          (e.preventDefaultCB >> remove).when_(e.key == "Enter" || e.key == " ")
        )
    )
  }

  def apply(props: Props): VdomElement = component(props)

  private val component = ScalaComponent.builder[Props]("TerminalStaffing")
    .renderBackend[Backend]
    .build

  private object MovementDisplay {
    def displayPair(start: StaffMovement, end: StaffMovement): String = {
      val startDate = displayDate(start.time)
      val endDate = displayDate(end.time)
      val startDateForDisplay = if (startDate != displayDate(SDate.now().millisSinceEpoch)) startDate else ""
      val endDateForDisplay = if (startDate != endDate) endDate else ""
      val reasonForDisplay = start.reason.replace(" start", "") match {
        case "" => " (no reason given) "
        case r  => r
      }
      val createdBy = start.createdBy.getOrElse("unknown")
      s"${start.delta} @ $startDateForDisplay ${displayTime(start.time)} -> $endDateForDisplay ${displayTime(end.time)} $reasonForDisplay by $createdBy"
    }

    def displaySingle(movement: StaffMovement): String = {
      val startDate = displayDate(movement.time)
      val startDateForDisplay = if (startDate != displayDate(SDate.now().millisSinceEpoch)) startDate else ""
      val reasonForDisplay = movement.reason.replace(" start", "") match {
        case "" => " - "
        case r  => r
      }
      val createdBy = movement.createdBy.getOrElse("unknown")
      s"${movement.delta} @ $startDateForDisplay ${displayTime(movement.time)} -> ongoing $reasonForDisplay by $createdBy"
    }

    def displayTime(time: MilliDate): String = SDate(time).toHoursAndMinutes

    private def displayDate(time: MilliDate): String = SDate(time).ddMMyyString
  }

}

object FixedPoints {
  def addTerminalNameAndDate(rawFixedPoints: String, terminalName: Terminal): String = {
    val today: SDateLike = SDate.midnightThisMorning()
    val todayString = today.ddMMyyString

    val lines = rawFixedPoints.split("\n").toList.map(line => {
      val withoutTerminal = line.split(",").toList.map(_.trim)
      val withTerminal = withoutTerminal match {
        case fpName :: tail => fpName :: terminalName.toString :: todayString :: tail
        case _              => Nil
      }
      withTerminal.mkString(", ")
    })
    lines.mkString("\n")
  }
}
