describe('Global error handler', () => {

  interface ErrorResponse {
    logger?: string;
    level?: string;
  }

  const parsePostData = (string): ErrorResponse => {
    const postData: ErrorResponse = {};
    string.split("&").map((kv) => {
      const [key, value] = kv.split("=");
      postData[key] = value
    });
    return postData
  }


  const preventExceptionFromFailingTest = (): void => {
    cy.on('uncaught:exception', () => false);
  }

  const triggerError = (): void => {
    cy.window().should((win) => {
      expect(win.onerror, 'global error handler registered').to.be.a('function');
    });
    cy.window().then((win) => {
      win.dispatchEvent(new Event("error"))
    });
  }

  const confirmMessage = "Sorry, we have encountered an error. The error has been logged. Would you like to reload the page?";

  it("should log an error event to the server and popup a confirmation dialog", () => {
    preventExceptionFromFailingTest();
    const confirm = cy.stub().returns(false);
    cy
      .asABorderForceOfficer()
      .visit('/')
      .intercept('POST', '/logging', {}).as('postLog');
    cy.on('window:confirm', confirm);
    triggerError();
    cy.wait('@postLog').then(xhr => {
      const postFields = parsePostData(xhr.request.body);
      expect(postFields.logger).to.equal("error");
      expect(postFields.level).to.equal("ERROR");
    });
    cy.wrap(confirm).should('have.been.calledOnceWith', confirmMessage);
  });

  const visitAndSettle = (): void => {
    cy.asABorderForceOfficer().visit('/');
    // the app can perform a further page load shortly after the initial visit completes
    cy.wait(2000);
  }

  const markWindow = (): void => {
    cy.window().then((win) => {
      win['pageLoadMarker'] = true;
    });
  }

  it("should reload the page if the user selects to", () => {
    preventExceptionFromFailingTest();
    visitAndSettle();
    markWindow();
    cy.on('window:confirm', () => true);
    triggerError();
    cy.window().should((win) => {
      expect(win['pageLoadMarker'], 'page has been reloaded').to.equal(undefined);
    });
  });

  it("should not reload the page if the user selects not to", () => {
    preventExceptionFromFailingTest();
    visitAndSettle();
    markWindow();
    cy.on('window:confirm', () => false);
    triggerError();
    cy.wait(1000);
    cy.window().its('pageLoadMarker').should('equal', true);
  });
});
