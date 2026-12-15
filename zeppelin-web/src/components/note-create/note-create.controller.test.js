describe('Controller: NoteCreateCtrl', function() {
  beforeEach(angular.mock.module('zeppelinWebApp'));

  let scope;
  let ctrl;
  let noteList;

  beforeEach(inject(function($injector, $rootScope, $controller) {
    noteList = $injector.get('noteListFactory');
    scope = $rootScope.$new();
    ctrl = $controller('NoteCreateCtrl', {
      $scope: scope,
      noteListFactory: noteList,
    });
  }));

  it('suggests the next copy suffix for the source path', function() {
    noteList.setNotes([
      {path: '/dsds (1)', id: '1'},
      {path: '/dsds (2)', id: '2'},
      {path: '/test name', id: '3'},
      {path: '/aa bb cc', id: '4'},
      {path: '/Untitled Note 6', id: '5'},
      {path: '/Sales 2025', id: '6'},
    ]);

    expect(ctrl.cloneNoteName('/test name')).toEqual('test name (1)');
    expect(ctrl.cloneNoteName('/aa bb cc')).toEqual('aa bb cc (1)');
    expect(ctrl.cloneNoteName('/Untitled Note 6')).toEqual('Untitled Note 6 (1)');
    expect(ctrl.cloneNoteName('/My_note')).toEqual('My_note (1)');
    expect(ctrl.cloneNoteName('/Sales 2025')).toEqual('Sales 2025 (1)');
    expect(ctrl.cloneNoteName('/dsds (2)')).toEqual('dsds (3)');
  });

  it('counts only "(n)" copies in the source folder when opening the clone dialog', function() {
    noteList.setNotes([
      {path: '/team/Revenue (USD)', id: '1'},
      {path: '/team/Revenue (USD) (10)', id: '2'},
      {path: '/team/Revenue (USD) (20) draft', id: '3'},
      {path: '/team/Revenue (USD) 30', id: '4'},
      {path: '/other/Revenue (USD) (40)', id: '5'},
    ]);

    ctrl.preVisible(true, '/team/Revenue (USD)');

    expect(scope.note.notename).toEqual('/team/Revenue (USD) (11)');
  });

  it('clones a trashed note into its original folder', function() {
    noteList.setNotes([
      {path: '/~Trash/team/Report (9)', id: '1'},
      {path: '/team/Report (2)', id: '2'},
    ]);

    ctrl.preVisible(true, '/~Trash/team/Report');

    expect(scope.note.notename).toEqual('/team/Report (3)');
  });
});
