describe('Skip to main content', () => {
  const skipLink = 'a[href="#main-content"]'
  const landmark = 'main#main-content'

  beforeEach(() => {
    cy.asABorderForceOfficerWithRoles(['staff:edit', 'arrival-simulation-upload', 'view-config'], 'nocheck')
  })

  const checkTarget = (regionClass: string, level: 'h1' | 'h2', heading: RegExp) => {
    cy.get('main, [role="main"]').should('have.length', 1).and('match', `${landmark}.${regionClass}`)
    cy.get(`${landmark} :is(h1, h2, h3, h4, h5, h6)`).first().should('match', level)
      .invoke('text').should('match', heading)
    cy.get(skipLink).should('have.length', 1).and('have.text', 'Skip to main content')
  }

  it('is the first keyboard stop, skips to the tab, and leaves the route unchanged', () => {
    cy.visit('/#terminal/T1/current/arrivals/')
    checkTarget('tab-content', 'h2', /^Queues & Arrivals$/)
    cy.get(skipLink).should('have.css', 'clip-path', 'inset(50%)')
    cy.location('hash').then(hash => {
      cy.press(Cypress.Keyboard.Keys.TAB)
      cy.focused().should('match', skipLink).and('have.css', 'clip-path', 'none')
      cy.press(Cypress.Keyboard.Keys.ENTER)
      cy.focused().should('match', landmark)
      cy.get(`${landmark} h2`).first().should($heading => {
        const {top, bottom} = $heading[0].getBoundingClientRect()
        // Scroll positions can round a fractional heading edge to a whole pixel.
        const roundingTolerance = 1
        expect(top).to.be.at.least(-roundingTolerance)
        expect(bottom).to.be.at.most($heading[0].ownerDocument.documentElement.clientHeight + roundingTolerance)
      })
      cy.location('hash').should('eq', hash)
      cy.press(Cypress.Keyboard.Keys.TAB)
      cy.focused().closest(landmark).should('exist')
    })
  })

  it('targets the main heading on port pages and follows terminal tab navigation', () => {
    const portPages: [string, RegExp][] = [
      ['/', /^Dashboard:/],
      ['/#config', /^Port configuration:/],
      ['/#status', /^Feeds status:/],
      ['/#trainingHub/dropInBooking', /^Training Hub$/],
      ['/#notFound', /^Page not found$/],
    ]

    portPages.forEach(([url, heading]) => {
      cy.visit(url)
      checkTarget('main-container', 'h1', heading)
    })

    cy.visit('/#terminal/T1/current/arrivals/')
    checkTarget('tab-content', 'h2', /^Queues & Arrivals$/)
    for (const tab of ['#desksAndQueuesTab', '#staffMovementsTab', '#simulationDayTab']) {
      cy.get(tab).click()
      checkTarget('tab-content', 'h2', /^Queues & Arrivals$/)
    }

    cy.get('#planning-tab').click()
    checkTarget('tab-content', 'h2', /^Planning$/)
    cy.get('#monthlyStaffingTab, #ShiftsTab').click()
    checkTarget('tab-content', 'h2', /^Staffing$/)
    cy.get('#terminalDashboardTab').click()
    checkTarget('tab-content', 'h2', /^Dashboard$/)
  })
})
