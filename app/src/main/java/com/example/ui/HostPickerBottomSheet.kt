package com.example.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import com.example.R
import com.example.databinding.BottomSheetHostsBinding
import com.example.databinding.ItemBondedHostBinding
import com.example.hid.BondedHost
import com.example.hid.HostCategory
import com.google.android.material.bottomsheet.BottomSheetDialogFragment

class HostPickerBottomSheet : BottomSheetDialogFragment() {

    var hosts: List<BondedHost> = emptyList()
    var onHostSelected: ((BondedHost) -> Unit)? = null
    var onOpenBluetoothSettings: (() -> Unit)? = null
    var onMakeDiscoverable: (() -> Unit)? = null

    private var _binding: BottomSheetHostsBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = BottomSheetHostsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.hostsListContainer.removeAllViews()
        if (hosts.isEmpty()) {
            binding.emptyHostsContainer.visibility = View.VISIBLE
            binding.hostsListContainer.visibility = View.GONE
        } else {
            binding.emptyHostsContainer.visibility = View.GONE
            binding.hostsListContainer.visibility = View.VISIBLE
            val inflater = LayoutInflater.from(requireContext())
            hosts.forEach { host ->
                val itemBinding = ItemBondedHostBinding.inflate(
                    inflater,
                    binding.hostsListContainer,
                    false
                )
                itemBinding.hostName.text = host.name
                itemBinding.hostAddress.text = host.address
                itemBinding.hostLastUsedBadge.visibility =
                    if (host.isLastConnected) View.VISIBLE else View.GONE
                val iconRes = when (host.category) {
                    HostCategory.COMPUTER -> R.drawable.ic_computer
                    HostCategory.PHONE_OR_TABLET -> R.drawable.ic_smartphone
                    HostCategory.OTHER -> R.drawable.ic_bluetooth
                }
                itemBinding.hostIcon.setImageResource(iconRes)
                itemBinding.root.setOnClickListener {
                    onHostSelected?.invoke(host)
                    dismiss()
                }
                binding.hostsListContainer.addView(itemBinding.root)
            }
        }

        binding.btnSheetBtSettings.setOnClickListener {
            onOpenBluetoothSettings?.invoke()
            dismiss()
        }
        binding.btnSheetDiscoverable.setOnClickListener {
            onMakeDiscoverable?.invoke()
            dismiss()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val TAG = "HostPickerBottomSheet"
    }
}
