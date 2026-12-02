// Account Management page only.
// The Change role item in each row's menu opens one shared dialog, filled in with that
// row's account. The server re-checks every rule when the form is submitted.
(function () {
    var dialog = document.getElementById('change-role-dialog');
    if (!dialog) {
        return;
    }
    var form = dialog.querySelector('form');
    var saveButton = form.querySelector('button[type="submit"]');
    var roleInputs = form.querySelectorAll('input[name="newRole"]');
    var currentRole = null;

    // Save only becomes available once a different role is picked
    function updateSaveButton() {
        var picked = form.querySelector('input[name="newRole"]:checked');
        saveButton.disabled = picked === null || picked.value === currentRole;
    }

    document.querySelectorAll('.am-change-role').forEach(function (item) {
        item.addEventListener('click', function () {
            // Disabled for the Super Admin and for your own account
            if (item.getAttribute('aria-disabled') === 'true') {
                return;
            }
            currentRole = item.dataset.currentRole;
            form.action = item.dataset.action;
            // No visible heading, so screen readers still hear whose role is changing
            dialog.setAttribute('aria-label', 'Change role for ' + item.dataset.userName);
            roleInputs.forEach(function (input) {
                input.checked = input.value === currentRole;
            });
            updateSaveButton();

            var menu = item.closest('[popover]');
            if (menu) {
                menu.hidePopover();
            }
            dialog.showModal();
        });
    });

    roleInputs.forEach(function (input) {
        input.addEventListener('change', updateSaveButton);
    });

    dialog.querySelector('.am-dialog-cancel').addEventListener('click', function () {
        dialog.close();
    });

    // Prevent a double submission while the page reloads
    form.addEventListener('submit', function () {
        saveButton.disabled = true;
    });
})();
