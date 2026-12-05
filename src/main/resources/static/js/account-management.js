// Account Management page only.
// The Change role and Suspend items in each row's menu open one shared dialog each,
// filled in with that row's account. The server re-checks every rule when a form is submitted.
(function () {
    var roleDialog = document.getElementById('change-role-dialog');
    var suspendDialog = document.getElementById('suspend-dialog');
    if (!roleDialog || !suspendDialog) {
        return;
    }

    // Shared by both dialogs: Cancel closes, and Save can't be pressed twice while the page reloads
    [roleDialog, suspendDialog].forEach(function (dialog) {
        dialog.querySelector('.am-dialog-cancel').addEventListener('click', function () {
            dialog.close();
        });
        dialog.querySelector('form').addEventListener('submit', function () {
            dialog.querySelector('button[type="submit"]').disabled = true;
        });
    });

    // Opens a dialog from a menu item; items are disabled for the Super Admin and your own account
    function openFrom(selector, dialog, fill) {
        document.querySelectorAll(selector).forEach(function (item) {
            item.addEventListener('click', function () {
                if (item.getAttribute('aria-disabled') === 'true') {
                    return;
                }
                dialog.querySelector('form').action = item.dataset.action;
                fill(item);

                var menu = item.closest('[popover]');
                if (menu) {
                    menu.hidePopover();
                }
                dialog.showModal();
            });
        });
    }

    // Change role: Save only becomes available once a different role is picked
    var roleForm = roleDialog.querySelector('form');
    var saveButton = roleForm.querySelector('button[type="submit"]');
    var roleInputs = roleForm.querySelectorAll('input[name="newRole"]');
    var currentRole = null;

    function updateSaveButton() {
        var picked = roleForm.querySelector('input[name="newRole"]:checked');
        saveButton.disabled = picked === null || picked.value === currentRole;
    }

    roleInputs.forEach(function (input) {
        input.addEventListener('change', updateSaveButton);
    });

    openFrom('.am-change-role', roleDialog, function (item) {
        currentRole = item.dataset.currentRole;
        // No visible heading, so screen readers still hear whose role is changing
        roleDialog.setAttribute('aria-label', 'Change role for ' + item.dataset.userName);
        roleInputs.forEach(function (input) {
            input.checked = input.value === currentRole;
        });
        updateSaveButton();
    });

    // Suspend / unsuspend: one question and a confirm button
    var suspendQuestion = document.getElementById('suspend-question');
    var suspendInput = suspendDialog.querySelector('input[name="suspend"]');
    var suspendButton = suspendDialog.querySelector('button[type="submit"]');

    openFrom('.am-suspend', suspendDialog, function (item) {
        var verb = 'Unsuspend';
        suspendInput.value = 'false';
        if (item.dataset.suspend === 'true') {
            verb = 'Suspend';
            suspendInput.value = 'true';
        }
        suspendQuestion.textContent = verb + ' ' + item.dataset.userName + '?';
        suspendButton.textContent = verb;
        suspendButton.disabled = false;
    });
})();
