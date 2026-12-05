describe('Controller: ResultCtrl', function() {
  beforeEach(angular.mock.module('zeppelinWebApp'));

  let scope;
  let controller;
  let resultMock = {
  };
  let configMock = {
  };
  let paragraphMock = {
    id: 'p1',
    results: {
      msg: [],
    },
  };
  let route = {
    current: {
      pathParams: {
        noteId: 'noteId',
      },
    },
  };

  beforeEach(inject(function($controller, $rootScope) {
    scope = $rootScope.$new();
    scope.$parent = $rootScope.$new(true, $rootScope);
    scope.$parent.paragraph = paragraphMock;

    controller = $controller('ResultCtrl', {
      $scope: scope,
      $route: route,
    });

    scope.init(resultMock, configMock, paragraphMock, 1);
  }));

  it('scope should be initialized', function() {
    expect(scope).toBeDefined();
    expect(controller).toBeDefined();
  });

  describe('copyToClipboard', function() {
    let tableResultMock;
    let tableConfigMock;
    let tableParagraphMock;
    let clipboardText;

    beforeEach(inject(function($controller, $rootScope) {
      tableResultMock = {
        type: 'TABLE',
        data: 'name\tcount\na\t12\nb\t24\n',
      };
      tableConfigMock = {
        graph: {
          mode: 'table',
          height: 300,
          optionOpen: false,
          setting: {},
        },
      };
      tableParagraphMock = {
        id: 'p2',
        results: {
          msg: [tableResultMock],
        },
      };

      scope = $rootScope.$new();
      scope.$parent = $rootScope.$new(true, $rootScope);
      scope.$parent.paragraph = tableParagraphMock;

      controller = $controller('ResultCtrl', {
        $scope: scope,
        $route: route,
      });

      scope.init(tableResultMock, tableConfigMock, tableParagraphMock, 0);

      clipboardText = null;
      spyOn(navigator.clipboard, 'writeText').and.callFake(function(text) {
        clipboardText = text;
        return Promise.resolve();
      });
    }));

    it('should copy TSV with header row to clipboard', function(done) {
      scope.copyToClipboard('\t');
      setTimeout(function() {
        expect(navigator.clipboard.writeText).toHaveBeenCalled();
        let lines = clipboardText.split('\n').filter(function(l) {
          return l.length > 0;
        });
        expect(lines[0]).toBe('name\tcount');
        expect(lines[1]).toBe('a\t12');
        expect(lines[2]).toBe('b\t24');
        done();
      }, 0);
    });

    it('should copy CSV with header row to clipboard', function(done) {
      scope.copyToClipboard(',');
      setTimeout(function() {
        expect(navigator.clipboard.writeText).toHaveBeenCalled();
        let lines = clipboardText.split('\n').filter(function(l) {
          return l.length > 0;
        });
        expect(lines[0]).toBe('name,count');
        expect(lines[1]).toBe('a,12');
        done();
      }, 0);
    });

    it('should quote cell values that contain the delimiter', function(done) {
      let specialResultMock = {
        type: 'TABLE',
        data: 'col1\tcol2\nhello,world\t42\n',
      };
      let specialParagraphMock = {
        id: 'p3',
        results: {
          msg: [specialResultMock],
        },
      };

      inject(function($controller, $rootScope) {
        let specialScope = $rootScope.$new();
        specialScope.$parent = $rootScope.$new(true, $rootScope);
        specialScope.$parent.paragraph = specialParagraphMock;
        $controller('ResultCtrl', {$scope: specialScope, $route: route});
        specialScope.init(specialResultMock, tableConfigMock, specialParagraphMock, 0);

        specialScope.copyToClipboard(',');
        setTimeout(function() {
          let lines = clipboardText.split('\n').filter(function(l) {
            return l.length > 0;
          });
          // "hello,world" contains comma — must be quoted for CSV
          expect(lines[1]).toBe('"hello,world",42');
          done();
        }, 0);
      });
    });

    it('should quote cell values that contain double quotes', function(done) {
      let quoteResultMock = {
        type: 'TABLE',
        data: 'col1\tcol2\nsay "hi"\t1\n',
      };
      let quoteParagraphMock = {
        id: 'p4',
        results: {
          msg: [quoteResultMock],
        },
      };

      inject(function($controller, $rootScope) {
        let quoteScope = $rootScope.$new();
        quoteScope.$parent = $rootScope.$new(true, $rootScope);
        quoteScope.$parent.paragraph = quoteParagraphMock;
        $controller('ResultCtrl', {$scope: quoteScope, $route: route});
        quoteScope.init(quoteResultMock, tableConfigMock, quoteParagraphMock, 0);

        quoteScope.copyToClipboard('\t');
        setTimeout(function() {
          let lines = clipboardText.split('\n').filter(function(l) {
            return l.length > 0;
          });
          expect(lines[1]).toBe('"say ""hi"""\t1');
          done();
        }, 0);
      });
    });

    it('should quote header values that contain double quotes', function(done) {
      let headerQuoteResultMock = {
        type: 'TABLE',
        data: 'col "A"\tcol2\nval1\t1\n',
      };
      let headerQuoteParagraphMock = {
        id: 'p5',
        results: {
          msg: [headerQuoteResultMock],
        },
      };

      inject(function($controller, $rootScope) {
        let headerScope = $rootScope.$new();
        headerScope.$parent = $rootScope.$new(true, $rootScope);
        headerScope.$parent.paragraph = headerQuoteParagraphMock;
        $controller('ResultCtrl', {$scope: headerScope, $route: route});
        headerScope.init(headerQuoteResultMock, tableConfigMock, headerQuoteParagraphMock, 0);

        headerScope.copyToClipboard('\t');
        setTimeout(function() {
          let lines = clipboardText.split('\n').filter(function(l) {
            return l.length > 0;
          });
          expect(lines[0]).toBe('"col ""A"""\tcol2');
          done();
        }, 0);
      });
    });
  });

  describe('terminal authorization relay', function() {
    let terminalScope;
    let httpBackend;
    let browserWindow;
    let terminalIframe;
    let terminalContainer;
    const terminalParagraph = {
      id: 'paragraph-1',
      results: {
        msg: [{type: 'ANGULAR', data: ''}, {type: 'TEXT', data: ''}],
      },
    };

    beforeEach(inject(function($controller, $rootScope, $httpBackend, $window) {
      httpBackend = $httpBackend;
      browserWindow = $window;
      httpBackend.whenGET(/\/api\/helium\//).respond(200, {body: []});
      terminalScope = $rootScope.$new();
      terminalScope.$parent.paragraph = terminalParagraph;
      $controller('ResultCtrl', {
        $scope: terminalScope,
        $route: {
          current: {
            pathParams: {
              noteId: 'note-1',
            },
          },
        },
        baseUrlSrv: {
          getRestApiBase: function() {
            return '/api';
          },
        },
        heliumService: {
          getVisualizationCachedPackages: function() {
            return [];
          },
          getVisualizationCachedPackageOrder: function() {
            return [];
          },
        },
      });
      terminalScope.init(terminalParagraph.results.msg[0], {}, terminalParagraph, 0);

      terminalContainer = browserWindow.document.createElement('div');
      terminalContainer.id = 'pparagraph-1_0_angular';
      terminalIframe = browserWindow.document.createElement('iframe');
      terminalIframe.setAttribute('data-zeppelin-terminal', 'true');
      Object.defineProperty(terminalIframe, 'src', {
        configurable: true,
        writable: true,
        value: terminalUrl('challenge-1'),
      });
      terminalContainer.appendChild(terminalIframe);
      browserWindow.document.body.appendChild(terminalContainer);
    }));

    afterEach(function() {
      if (terminalScope && !terminalScope.$$destroyed) {
        terminalScope.$destroy();
      }
      if (terminalContainer && terminalContainer.parentNode) {
        terminalContainer.parentNode.removeChild(terminalContainer);
      }
      try {
        httpBackend.flush();
      } catch (error) {
        if (!/No pending request/.test(error.message)) {
          throw error;
        }
      }
      httpBackend.verifyNoOutstandingExpectation();
      httpBackend.verifyNoOutstandingRequest();
    });

    function terminalUrl(challenge) {
      return browserWindow.location.origin + '/terminal/#noteId=note-1' +
        '&paragraphId=paragraph-1&challenge=' + challenge;
    }

    function request(challenge) {
      return {
        type: 'ZEPPELIN_TERMINAL_AUTH_REQUEST',
        noteId: 'note-1',
        paragraphId: 'paragraph-1',
        challenge: challenge,
      };
    }

    function dispatchRequest(data, origin) {
      browserWindow.dispatchEvent(new browserWindow.MessageEvent('message', {
        data: data,
        origin: origin || new browserWindow.URL(terminalIframe.src).origin,
        source: terminalIframe.contentWindow,
      }));
    }

    it('posts a proof only to the matching terminal iframe origin', function() {
      spyOn(terminalIframe.contentWindow, 'postMessage');
      httpBackend.expectPOST(
        '/api/notebook/note-1/paragraph/paragraph-1/terminal-auth',
        {challenge: 'challenge-1'}
      ).respond(200, {body: 'proof-1'});

      dispatchRequest(request('challenge-1'));
      httpBackend.flush();

      expect(terminalIframe.contentWindow.postMessage).toHaveBeenCalledWith({
        type: 'ZEPPELIN_TERMINAL_AUTH_RESPONSE',
        noteId: 'note-1',
        paragraphId: 'paragraph-1',
        challenge: 'challenge-1',
        proof: 'proof-1',
      }, new browserWindow.URL(terminalIframe.src).origin);
    });

    it('rejects messages whose source metadata does not match the iframe', function() {
      spyOn(terminalIframe.contentWindow, 'postMessage');

      dispatchRequest(request('challenge-1'), 'https://invalid.example');
      dispatchRequest(Object.assign({}, request('challenge-1'), {paragraphId: 'other-paragraph'}));
      dispatchRequest(Object.assign({}, request('challenge-1'), {challenge: 'other-challenge'}));

      expect(terminalIframe.contentWindow.postMessage).not.toHaveBeenCalled();
    });

    it('rejects a terminal request for a different note', function() {
      spyOn(terminalIframe.contentWindow, 'postMessage');
      terminalIframe.src = browserWindow.location.origin + '/terminal/#noteId=other-note' +
        '&paragraphId=paragraph-1&challenge=challenge-1';

      dispatchRequest(Object.assign({}, request('challenge-1'), {noteId: 'other-note'}));

      expect(terminalIframe.contentWindow.postMessage).not.toHaveBeenCalled();
    });

    it('deduplicates requests and drops an older asynchronous response', function() {
      spyOn(terminalIframe.contentWindow, 'postMessage');
      httpBackend.expectPOST(
        '/api/notebook/note-1/paragraph/paragraph-1/terminal-auth',
        {challenge: 'challenge-1'}
      ).respond(200, {body: 'proof-1'});
      dispatchRequest(request('challenge-1'));
      dispatchRequest(request('challenge-1'));

      terminalIframe.src = terminalUrl('challenge-2');
      httpBackend.expectPOST(
        '/api/notebook/note-1/paragraph/paragraph-1/terminal-auth',
        {challenge: 'challenge-2'}
      ).respond(200, {body: 'proof-2'});
      dispatchRequest(request('challenge-2'));
      dispatchRequest(request('challenge-2'));
      httpBackend.flush();

      expect(terminalIframe.contentWindow.postMessage.calls.count()).toBe(1);
      expect(terminalIframe.contentWindow.postMessage).toHaveBeenCalledWith({
        type: 'ZEPPELIN_TERMINAL_AUTH_RESPONSE',
        noteId: 'note-1',
        paragraphId: 'paragraph-1',
        challenge: 'challenge-2',
        proof: 'proof-2',
      }, new browserWindow.URL(terminalIframe.src).origin);
    });

    it('removes its message listener when the result scope is destroyed', function() {
      spyOn(terminalIframe.contentWindow, 'postMessage');
      terminalScope.$destroy();

      dispatchRequest(request('challenge-1'));

      expect(terminalIframe.contentWindow.postMessage).not.toHaveBeenCalled();
    });
  });
});
